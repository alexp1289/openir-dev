package com.openir.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.openir.platform.FileKind
import com.openir.settings.HudTimeout
import com.openir.settings.ScalingMode
import com.openir.settings.SuperResMode
import com.openir.settings.ThemeMode

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked, onChange)
    }
}

@Composable
private fun <T> ChoiceRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val rect = RoundedCornerShape(2.dp)
    // IntrinsicSize.Min + fillMaxHeight: every button takes the height of the tallest one in the row.
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { o ->
            val sel = selected == o
            Box(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                    .background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, rect)
                    .clickable { onSelect(o) }.padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 3,
                    color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Solid, edge-to-edge Settings screen (never a floating popup over the thermal canvas). */
@Composable
fun SettingsDialog(state: OpenIrState, hud: HudController, onClose: () -> Unit, onPickPhoto: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    var showDriver by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val s = state.settings
    val caps = state.services.capabilities
    val storage = state.services.storage
    Box(Modifier.fillMaxSize()) {
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) { // header paints edge-to-edge; content below applies its own insets
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                // Android relies on the system Back button/gesture; desktop keeps one close button (Esc also works).
                if (!caps.systemBack) TextButton({ s.flush(); onClose() }, shape = RoundedCornerShape(2.dp)) { Text("✕ Close") }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).verticalScroll(rememberScrollState())) { // full-width scroll surface: margins scroll too
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                ConnectedCameraCard(state)
                val registry = com.openir.device.CameraDriverRegistry.Default
                val brands = registry.manufacturers.size; val models = registry.manufacturers.sumOf { registry.modelsOf(it).size }
                NavCard("Supported Cameras", "$brands ${if (brands == 1) "manufacturer" else "manufacturers"} · $models ${if (models == 1) "model" else "models"}") { state.screen = Screen.SUPPORTED_CAMERAS }
                UnknownUsbNotice(state)

                HelpGuide(onShowWelcome = { s.welcomeSeen = false; state.screen = Screen.LIVE })

                Section("Demo Mode")
                val demoOn by state.camera.demoMode.collectAsState()
                SwitchRow("Demo Mode (simulated thermal feed)", demoOn) { state.camera.setDemoMode(it) }
                Text("Turns on automatically when no camera is connected and off when one is plugged in. Switch it manually to test palettes and the UI with a camera attached, or off to show the idle screen when unplugged.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Section("Appearance")
                ChoiceRow(ThemeMode.entries, s.themeMode, { it.label }) { s.themeMode = it }
                if (caps.brightnessBoost) SwitchRow("Boost brightness while live", s.brightnessBoost) { s.brightnessBoost = it }

                Section("Orientation (saved for this camera)")
                Text("Rotate or mirror the image for right-angle USB-C adapters or an upside-down mount. Spots and taps follow the image.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(com.openir.core.Rotation.entries, s.orientation.rotation, { "${it.degrees}°" }) { state.setOrientation(s.orientation.copy(rotation = it)) }
                SwitchRow("Mirror horizontally", s.mirrorH) { state.setOrientation(s.orientation.copy(mirrorH = it)) }
                SwitchRow("Mirror vertically", s.mirrorV) { state.setOrientation(s.orientation.copy(mirrorV = it)) }

                Section("Display")
                ChoiceRow(ScalingMode.entries, s.scalingMode, { it.label }) { s.scalingMode = it }
                SuperResolutionSetting(state)
                SwitchRow("Precise temperature (0.1°)", s.preciseDecimals) { s.preciseDecimals = it }
                SwitchRow("Temperature scale bar", s.showScaleBar) { s.showScaleBar = it }
                SwitchRow("Center spot", s.showCenterSpot) { s.showCenterSpot = it }
                SwitchRow("Auto hot spot", s.showHotSpot) { s.showHotSpot = it }
                SwitchRow("Auto cold spot", s.showColdSpot) { s.showColdSpot = it }
                SwitchRow("Second spot S2 with ΔT readout", s.spot2Enabled) { s.spot2Enabled = it; if (!it) state.dismissSpot2() }
                Text("Tap the image to place spot S1 (then S2 when enabled); tap a marker or long-press to remove it. ΔT = |S1 − S2|.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Section("Reflected ambient temperature")
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(s.unit.format(s.reflectedC, 1), Modifier.weight(1f), fontSize = 14.sp)
                    listOf(-5.0, -1.0, 1.0, 5.0).forEach { d ->
                        OutlinedButton({ s.reflectedC = s.unit.toCelsius(kotlin.math.round((s.unit.fromCelsius(s.reflectedC) + d) * 10) / 10.0).coerceIn(-50.0, 200.0) }, shape = RoundedCornerShape(2.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text(if (d > 0) "+${d.toInt()}" else "${d.toInt()}", fontSize = 13.sp) }
                    }
                }
                Text("Temperature of surroundings reflected by the target (default 22 °C). Affects readings only when the surface emissivity is not 0.95.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Section("Isotherm / Threshold Alarm")
                SwitchRow("Highlight pixels crossing a temperature", s.isothermEnabled) { s.isothermEnabled = it }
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

                Section("Temperature alarms")
                SwitchRow("High temperature alarm", s.alarmHighEnabled) { s.alarmHighEnabled = it }
                if (s.alarmHighEnabled) ThresholdRow("Alert above", s.alarmHighC, s.unit) { s.alarmHighC = it }
                SwitchRow("Low temperature alarm", s.alarmLowEnabled) { s.alarmLowEnabled = it }
                if (s.alarmLowEnabled) ThresholdRow("Alert below", s.alarmLowC, s.unit) { s.alarmLowC = it }
                SwitchRow("Audible alert (beep)", s.alarmSound) { s.alarmSound = it }
                Text("A banner shows while the hottest / coldest pixel crosses a limit.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Section("Controls")
                Text("Auto-hide controls after", fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(HudTimeout.entries, s.hudTimeout, { it.label }) { s.hudTimeout = it }

                Section("Image quality")
                Text("Minimum Auto-Span", fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp))
                Text("Keeps the colour bar at least this wide while auto-ranging, so uniform surfaces don't amplify sensor noise into false detail. Locked spans stay exact.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(com.openir.core.AutoSpan.PRESETS_C, s.minAutoSpanC, { com.openir.core.AutoSpan.label(s.unit, it) }) { s.minAutoSpanC = it }
                Text("Temporal denoising averages recent frames (motion-gated, no ghosting) to reveal faint heat signatures. Off keeps the raw 25 Hz zero-latency view.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(com.openir.core.DenoiseMode.entries, s.denoise, { it.label }) { s.denoise = it }

                Section("CSV temperature log")
                Text("Log CSV on the main screen saves center / max / min temperature over time to CSV/ in the save folder: a tiny alternative to video. Sample every:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(com.openir.core.CsvRate.entries, s.csvRate, { it.label }) { s.csvRate = it }

                Section("Video recording")
                SwitchRow("Also save synchronized radiometric stream (.oirs)", s.recordRadiometric) { s.recordRadiometric = it }

                Section("Photos & storage")
                SwitchRow("Include HUD overlays in saved media", s.includeOverlaysInMedia) { s.includeOverlaysInMedia = it }
                Text("Burns crosshair, spots, ROI box and color scale into Photos and Videos. Off saves clean thermal frames. Sidecar data is always saved.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SwitchRow("Also save raw 16-bit sidecar (.oir)", s.saveRawSidecar) { s.saveRawSidecar = it }
                SwitchRow("Also save temperatures (.radiometric.json)", s.saveRadiometricJson) { s.saveRadiometricJson = it }
                SwitchRow("Prompt to name after capture", s.promptRename) { s.promptRename = it }
                FolderRow("Save folder (Photos/ and Videos/ inside)", storage.describe(s.photoFolder, FileKind.DATA), onPickPhoto) { s.photoFolder = null }

                if (state.visible.available) {
                    Section("Visible-light camera")
                    OutlinedButton({ state.screen = Screen.LIVE; state.pipPanelOpen = true }, shape = RoundedCornerShape(2.dp)) { Text("Camera overlay & alignment…") }
                }
                Section("Calibration & profile")
                OutlinedButton({ state.screen = Screen.CALIBRATION }, shape = RoundedCornerShape(2.dp)) { Text("Calibrate (offset, emissivity & wizard)…") }
                Text("Export or import every setting (palette, folders, calibration, overlay…) as a .json profile.", Modifier.padding(top = 6.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({
                        state.scope.launch {
                            val name = timestampName().replace("OpenIR_", "OpenIR_settings_") + ".json"
                            val r = storage.write(s.photoFolder, FileKind.DATA, name, "application/json", s.exportJson().encodeToByteArray())
                            state.toast = when (r) { is com.openir.platform.SaveResult.Saved -> r.description; is com.openir.platform.SaveResult.Failed -> r.message }
                        }
                    }, shape = RoundedCornerShape(2.dp)) { Text("Export profile") }
                    state.services.textFilePicker?.let { picker ->
                        OutlinedButton({
                            state.scope.launch {
                                val text = picker.pickText("Import settings profile") ?: return@launch
                                state.toast = runCatching { "Imported ${s.importJson(text)} settings" }.getOrElse { "Import failed: ${it.message}" }
                            }
                        }, shape = RoundedCornerShape(2.dp)) { Text("Import profile") }
                    }
                }

                state.services.windowsDriver?.let { helper ->
                    Section("USB driver (Windows)")
                    Text("Windows needs the WinUSB driver bound to the camera for the raw radiometric stream.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton({ showDriver = true }, shape = RoundedCornerShape(2.dp)) { Text("USB driver helper…") }
                    if (showDriver) WindowsDriverDialog(helper, state) { showDriver = false }
                }
                state.services.allFilesAccess?.let { access ->
                    Text(if (state.allFilesGranted) "All Files Access: granted. Default folder is the root /OpenIR." else "All Files Access: not granted. The same OpenIR folder structure (photos, videos, logs/crashes, USB IR Camera Info) is saved inside Downloads/OpenIR.",
                        Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!state.allFilesGranted) OutlinedButton(access::request, shape = RoundedCornerShape(2.dp)) { Text("Grant All Files Access") }
                }
                state.services.installUsbPermissions?.let { install ->
                    Section("USB access")
                    TextButton({ state.scope.launch { state.toast = runCatching { install() }.getOrElse { "Failed: ${it.message}" } } }, shape = RoundedCornerShape(2.dp)) { Text("Install USB permissions (Linux udev rule)") }
                }
                Section("Support")
                NavCard("Diagnostics & Logs", "Capture logs, saved reports & USB IR camera info") { state.screen = Screen.DIAGNOSTICS }
                HorizontalDivider(Modifier.padding(top = 12.dp))
                SettingsFooter()
            }
            }
        }
    }
    // The Settings page covers the live view, so confirmations (e.g. "Cleared 3 log files") are drawn here.
    Toast(state.toast, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 24.dp, start = 16.dp, end = 16.dp))
    }
}

/** Limit editor: shows the limit in the display unit; steps are in whole degrees Celsius. */
@Composable
private fun ThresholdRow(label: String, limitC: Double, unit: com.openir.core.TempUnit, onChange: (Double) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$label ${unit.format(limitC, 0)}", Modifier.weight(1f), fontSize = 14.sp)
        listOf(-5.0, -1.0, 1.0, 5.0).forEach { d ->
            OutlinedButton({ onChange((limitC + d).coerceIn(-100.0, 1000.0)) }, shape = RoundedCornerShape(2.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text(if (d > 0) "+${d.toInt()}" else "${d.toInt()}", fontSize = 13.sp) }
        }
    }
}

@Composable
private fun FolderRow(title: String, path: String, onPick: () -> Unit, onReset: () -> Unit) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, fontSize = 13.sp)
        Text(path, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onPick, shape = RoundedCornerShape(2.dp)) { Text("Choose…") }
            TextButton(onReset, shape = RoundedCornerShape(2.dp)) { Text("Use default") }
        }
    }
}

/** Windows USB driver-binding helper: status check, 1-click WinUSB bind (bundled wdi-simple) or Zadig guidance, and restore. */
@Composable
private fun WindowsDriverDialog(helper: com.openir.platform.WindowsDriverHelper, state: OpenIrState, onClose: () -> Unit) {
    var status by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<com.openir.platform.DriverStatus?>(null) }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var result by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    fun check() { state.scope.launch { busy = true; status = runCatching { helper.status() }.getOrElse { com.openir.platform.DriverStatus(false, null, false, "Status check failed: ${it.message}") }; busy = false } }
    androidx.compose.runtime.LaunchedEffect(Unit) { check() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose, shape = RoundedCornerShape(4.dp),
        title = { Text("USB driver helper") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val st = status
                Text(when {
                    st == null -> "Checking…"
                    !st.deviceFound -> "No supported camera detected. Plug it in and check again."
                    st.usable -> "Camera ready: WinUSB driver is bound."
                    else -> "Camera found, but its driver is \"${st.driver ?: "unknown"}\" instead of WinUSB."
                }, fontSize = 14.sp)
                st?.let { Text(it.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
                result?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 8.dp)) }
                if (!helper.bundledWdiAvailable) {
                    Text("wdi-simple.exe is not bundled in this build. Manual route: download Zadig (zadig.akeo.ie), run it, choose Options → List All Devices, select your thermal camera (USB ID ${com.openir.device.CameraDriverRegistry.Default.usbIds.joinToString(" or ") { (v, p) -> hex4(v).drop(2) + ":" + hex4(p).drop(2) }}), pick WinUSB and press Install Driver.",
                        fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ check() }, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Check again") }
                    if (helper.bundledWdiAvailable) OutlinedButton({ state.scope.launch { busy = true; result = helper.bindWinUsb(); busy = false; check() } }, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Enable (WinUSB)") }
                }
                OutlinedButton({ state.scope.launch { busy = true; result = helper.restoreFactoryDriver(); busy = false; check() } }, enabled = !busy, shape = RoundedCornerShape(2.dp), modifier = Modifier.padding(top = 4.dp)) { Text("Restore factory driver") }
            }
        },
        confirmButton = { TextButton(onClose, shape = RoundedCornerShape(2.dp)) { Text("Close") } },
    )
}

private fun hex4(v: Int) = "0x" + v.toString(16).uppercase().padStart(4, '0')

/** Centered informational footer: app name, offline note, hardware compatibility and non-affiliation disclaimer. */
@Composable
private fun SettingsFooter() {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("OpenIR v${com.openir.AppInfo.VERSION}", style = MaterialTheme.typography.bodySmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = muted, textAlign = TextAlign.Center)
        Text("Fully offline: no accounts, cloud sync or telemetry.", style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.Center)
        Text("OpenIR is an independent open-source project and is not affiliated with or endorsed by any thermal camera manufacturer.",
            style = MaterialTheme.typography.bodySmall, color = muted.copy(alpha = 0.7f), textAlign = TextAlign.Center)
    }
}

/** "Super Resolution (512×384)": one row showing the active mode; tapping opens the Off / CPU / GPU picker. */
@Composable
private fun SuperResolutionSetting(state: OpenIrState) {
    var open by remember { mutableStateOf(false) }
    val gpu = state.supportsGpuSuperRes
    NavCard("Super Resolution (512×384)", state.superRes.label) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Super Resolution (512×384)") },
        text = {
            Column {
                SuperResMode.entries.forEach { m ->
                    val enabled = m.isSelectable(gpu)
                    val selected = state.superRes == m
                    val textColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = enabled) { if (state.setSuperRes(m)) open = false }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null, enabled = enabled)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(m.optionLabel(gpu), style = MaterialTheme.typography.titleMedium, color = textColor)
                            Text(m.subtitle(gpu), fontSize = 13.sp, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else textColor)
                        }
                    }
                }
                Text("Display only: spots, ROI, isotherms and CSV always read the native sensor matrix.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Close") } },
    )
}
