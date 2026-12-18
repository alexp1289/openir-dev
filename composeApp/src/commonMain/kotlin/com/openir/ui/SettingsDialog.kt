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
import com.openir.settings.DdeMode
import com.openir.settings.SuperResMode
import com.openir.settings.ddeSummary
import com.openir.settings.superResSummary
import com.openir.settings.ThemeMode

@Composable
internal fun Section(title: String) {
    Text(title, Modifier.padding(top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked, onChange)
    }
}

/** Row whose label comes from the search catalog, so the index and the UI share one string and the row is a jump target. */
@Composable
internal fun SwitchRow(entry: SettingEntry, checked: Boolean, onChange: (Boolean) -> Unit) {
    // The catalog summary doubles as the plain-language "what is this for" line under the switch.
    Column(Modifier.settingAnchor(entry.id)) {
        SwitchRow(entry.title, checked, onChange)
        if (entry.summary.isNotEmpty()) Text(entry.summary, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
        // A search result for a row that only exists while this toggle is on lands here; say why, until the toggle is on.
        val note = LocalSettingsSearch.current?.note
        if (!checked && note != null && note.first == entry.id) Text(note.second, Modifier.padding(bottom = 6.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun <T> ChoiceRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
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
fun SettingsDialog(state: OpenIrState, hud: HudController, onClose: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val s = state.settings
    val caps = state.services.capabilities
    val storage = state.services.storage
    val search = state.settingsSearch
    val availability = SettingsAvailability(
        hasUsbSetup = hasUsbSetup(state), hasBrightnessBoost = caps.brightnessBoost, hasMicrophone = state.services.microphone != null,
        hasAllFilesAccess = state.services.allFilesAccess != null, hasVisibleCamera = state.visible.available,
        hasGainSwitching = gainSwitchingAvailable(state), hasVideoRecording = state.services.videoEncoder != null,
    )
    Box(Modifier.fillMaxSize()) {
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) { // header paints edge-to-edge; content below applies its own insets
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                // Android relies on the system Back button/gesture; desktop keeps one close button (Esc also works).
                if (!caps.systemBack) TextButton({ s.flush(); search.reset(); onClose() }, shape = RoundedCornerShape(2.dp)) { Text("✕ Close") }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).verticalScroll(rememberScrollState())) { // full-width scroll surface: margins scroll too
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                SettingsSearchBar(search)
                if (search.query.isNotBlank()) {
                    SettingsSearchResults(state, search, availability, enabledParents = buildSet { if (s.showHistogram) add(SettingsCatalog.HISTOGRAM.id) })
                    return@Column
                }
                ConnectedCameraCard(state)
                val registry = com.openir.device.CameraDriverRegistry.Default
                val brands = registry.manufacturers.size; val models = registry.manufacturers.sumOf { registry.modelsOf(it).size }
                NavCard("Supported Cameras", "$brands ${if (brands == 1) "manufacturer" else "manufacturers"} · $models ${if (models == 1) "model" else "models"}") { state.screen = Screen.SUPPORTED_CAMERAS }
                UnknownUsbNotice(state)

                NavCard("Controls & Help Guide", helpGuideSummary()) { state.screen = Screen.SETTINGS_HELP }
                NavCard("File Access and Storage", storageSummary(state.services.allFilesAccess?.let { state.allFilesGranted }, storage.describe(s.photoFolder, FileKind.DATA))) { state.screen = Screen.SETTINGS_STORAGE }

                val demoOn by state.camera.demoMode.collectAsState()
                NavCard("Demo Mode", demoSummary(demoOn)) { state.screen = Screen.SETTINGS_DEMO }
                NavCard("Display & GPU", displaySummary(s, state.superRes, state.frame?.profile?.width, state.frame?.profile?.height, state.ddeMode)) { state.screen = Screen.SETTINGS_DISPLAY }
                NavCard("HUD & Overlays", hudSummary(s)) { state.screen = Screen.SETTINGS_HUD }
                NavCard("Capture & Media", captureSummary(s, storage.describe(s.photoFolder, FileKind.DATA))) { state.screen = Screen.SETTINGS_CAPTURE }

                NavCard("Reflected Ambient Temperature", reflectedSummary(s)) { state.screen = Screen.SETTINGS_REFLECTED }
                NavCard("Calibration & Profile", profileSummary(state.customCorrectionActive)) { state.screen = Screen.SETTINGS_PROFILE }
                if (hasUsbSetup(state)) NavCard("USB Driver & Access", usbSetupSummary(state)) { state.screen = Screen.SETTINGS_USB }
                NavCard("Diagnostics & Logs", "Capture logs, saved reports, and USB IR camera info") { state.screen = Screen.DIAGNOSTICS }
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
internal fun ThresholdRow(label: String, limitC: Double, unit: com.openir.core.TempUnit, onChange: (Double) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$label ${unit.format(limitC, 0)}", Modifier.weight(1f), fontSize = 14.sp)
        listOf(-5.0, -1.0, 1.0, 5.0).forEach { d ->
            OutlinedButton({ onChange((limitC + d).coerceIn(-100.0, 1000.0)) }, shape = RoundedCornerShape(2.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text(if (d > 0) "+${d.toInt()}" else "${d.toInt()}", fontSize = 13.sp) }
        }
    }
}

@Composable
internal fun FolderRow(title: String, path: String, onPick: () -> Unit, onReset: () -> Unit) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, fontSize = 13.sp)
        Text(path, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onPick, shape = RoundedCornerShape(2.dp)) { Text("Choose…") }
            TextButton(onReset, shape = RoundedCornerShape(2.dp)) { Text("Use Default") }
        }
    }
}

/** Windows USB driver-binding helper: status check, 1-click WinUSB bind (bundled wdi-simple) or Zadig guidance, and restore. */
@Composable
internal fun WindowsDriverDialog(helper: com.openir.platform.WindowsDriverHelper, state: OpenIrState, onClose: () -> Unit) {
    var status by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<com.openir.platform.DriverStatus?>(null) }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var result by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    fun check() { state.scope.launch { busy = true; status = runCatching { helper.status() }.getOrElse { com.openir.platform.DriverStatus(false, null, false, "Couldn't check the driver. Try again, or restart OpenIR. (${it.message})") }; busy = false } }
    androidx.compose.runtime.LaunchedEffect(Unit) { check() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose, shape = RoundedCornerShape(4.dp),
        title = { Text("USB Driver Helper") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val st = status
                Text(when {
                    st == null -> "Checking…"
                    !st.deviceFound -> "No supported camera detected. Plug it in and check again."
                    st.usable -> "Camera ready—the WinUSB driver is bound."
                    else -> "Camera found, but its driver is \"${st.driver ?: "unknown"}\" instead of WinUSB."
                }, fontSize = 14.sp)
                st?.let { Text(it.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
                result?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 8.dp)) }
                if (!helper.bundledWdiAvailable) {
                    Text("wdi-simple.exe is not bundled in this build. Manual route: download Zadig (zadig.akeo.ie), run it, choose Options → List All Devices, select your thermal camera (USB ID ${com.openir.device.CameraDriverRegistry.Default.usbIds.joinToString(" or ") { (v, p) -> hex4(v).drop(2) + ":" + hex4(p).drop(2) }}), pick WinUSB, and press Install Driver.",
                        fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ check() }, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Check Again") }
                    if (helper.bundledWdiAvailable) OutlinedButton({ state.scope.launch { busy = true; result = helper.bindWinUsb(); busy = false; check() } }, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Enable (WinUSB)") }
                }
                OutlinedButton({ state.scope.launch { busy = true; result = helper.restoreFactoryDriver(); busy = false; check() } }, enabled = !busy, shape = RoundedCornerShape(2.dp), modifier = Modifier.padding(top = 4.dp)) { Text("Restore Factory Driver") }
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
        Text("Fully offline—no accounts, cloud sync, or telemetry.", style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.Center)
        Text("OpenIR is an independent open-source project and is not affiliated with or endorsed by any thermal camera manufacturer.",
            style = MaterialTheme.typography.bodySmall, color = muted.copy(alpha = 0.7f), textAlign = TextAlign.Center)
    }
}

/** One selectable choice in a [GpuModePicker]. */
internal class ModeOption(val title: String, val subtitle: String, val enabled: Boolean, val selected: Boolean, val onSelect: () -> Boolean)

/** Row showing the active mode (title + [summary]); tapping opens a picker of mutually exclusive [options] (disabled ones are greyed out). */
@Composable
internal fun GpuModePicker(title: String, summary: String, options: List<ModeOption>, footer: String? = null) {
    var open by remember { mutableStateOf(false) }
    NavCard(title, summary) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                options.forEach { o ->
                    val textColor = if (o.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = o.enabled) { if (o.onSelect()) open = false }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(o.selected, onClick = null, enabled = o.enabled)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(o.title, style = MaterialTheme.typography.titleMedium, color = textColor)
                            Text(o.subtitle, fontSize = 13.sp, color = if (o.enabled) MaterialTheme.colorScheme.onSurfaceVariant else textColor)
                        }
                    }
                }
                footer?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Close") } },
    )
}

/** "Super Resolution": Off / CPU / GPU (Recommended); the subtitle shows the live `W×H → 2W×2H` readout while active. */
@Composable
internal fun SuperResolutionSetting(state: OpenIrState) {
    val gpu = state.supportsGpuShaders
    GpuModePicker(
        SettingsCatalog.SUPER_RES.title, superResSummary(state.superRes, state.frame?.profile?.width, state.frame?.profile?.height),
        SuperResMode.entries.map { m -> ModeOption(m.optionLabel(gpu), m.subtitle(gpu), m.isSelectable(gpu), state.superRes == m) { state.setSuperRes(m) } },
        "Display only—spots, ROI, isotherms, and CSV always read the original sensor data.",
    )
}

/** "Detail Enhancement (DDE)": Off / CPU / GPU (Recommended) selector. */
@Composable
internal fun DetailEnhancementModeSetting(state: OpenIrState) {
    val gpu = state.supportsGpuShaders
    GpuModePicker(
        SettingsCatalog.DDE.title, ddeSummary(state.ddeMode, state.settings.ddeStrengthPercent),
        DdeMode.entries.map { m -> ModeOption(m.optionLabel(gpu), m.subtitle(gpu), m.isSelectable(gpu), state.ddeMode == m) { state.setDdeMode(m) } },
        "Display only—spots, ROI, isotherms, and CSV always read the original sensor data.",
    )
}
