package com.openir.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.platform.FileKind
import com.openir.settings.AppSettings
import kotlinx.coroutines.launch

// Root-Settings submenus that replace the former inline sections (Demo Mode, Reflected ambient temperature,
// Calibration & profile, USB driver / access). Each has a live-summary subtitle on the root card.

/** Subtitle under the "Demo Mode" row. */
fun demoSummary(on: Boolean): String = if (on) "On · simulated thermal feed" else "Off · live camera or idle screen"

/** Subtitle under the "Reflected Ambient Temperature" row. */
fun reflectedSummary(s: AppSettings): String = "${s.unit.format(s.reflectedC, 1)} reflected ambient"

/** Subtitle under the "Calibration & Profile" row. */
fun profileSummary(customCorrectionActive: Boolean): String =
    "${if (customCorrectionActive) "Custom calibration active" else "Factory calibration"} · Export / import .json profile"

@Composable
private fun SubHint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun DemoSettingsScreen(state: OpenIrState, hud: HudController) {
    SubPage(state, hud, "Demo Mode", { state.screen = Screen.SETTINGS }) {
        val demoOn by state.camera.demoMode.collectAsState()
        SwitchRow("Demo Mode (simulated thermal feed)", demoOn) { state.camera.setDemoMode(it) }
        SubHint("Turns on automatically when no camera is connected and off when one is plugged in. Switch it manually to test palettes and the UI with a camera attached, or off to show the idle screen when unplugged.")
    }
}

@Composable
fun ReflectedSettingsScreen(state: OpenIrState, hud: HudController) {
    val s = state.settings
    SubPage(state, hud, "Reflected Ambient Temperature", { state.screen = Screen.SETTINGS }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.unit.format(s.reflectedC, 1), Modifier.weight(1f), fontSize = 14.sp)
            listOf(-5.0, -1.0, 1.0, 5.0).forEach { d ->
                OutlinedButton({ s.reflectedC = s.unit.toCelsius(kotlin.math.round((s.unit.fromCelsius(s.reflectedC) + d) * 10) / 10.0).coerceIn(-50.0, 200.0) }, shape = RoundedCornerShape(2.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text(if (d > 0) "+${d.toInt()}" else "${d.toInt()}", fontSize = 13.sp) }
            }
        }
        SubHint("Temperature of surroundings reflected by the target (default 22 °C). Affects readings only when the surface emissivity is not 0.95.")
    }
}

@Composable
fun ProfileSettingsScreen(state: OpenIrState, hud: HudController) {
    val s = state.settings
    val storage = state.services.storage
    SubPage(state, hud, "Calibration & Profile", { state.screen = Screen.SETTINGS }) {
        OutlinedButton({ state.screen = Screen.CALIBRATION }, shape = RoundedCornerShape(2.dp)) { Text("Calibrate (offset, emissivity & wizard)…") }
        SubHint("Export or import every setting (palette, folders, calibration, overlay…) as a .json profile.", Modifier.padding(top = 6.dp))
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
    }
}

/** True when this platform offers a USB driver helper (Windows) or USB permission installer (Linux). */
internal fun hasUsbSetup(state: OpenIrState): Boolean =
    state.services.windowsDriver != null || state.services.installUsbPermissions != null

internal fun usbSetupSummary(state: OpenIrState): String = listOfNotNull(
    state.services.windowsDriver?.let { "WinUSB driver helper" },
    state.services.installUsbPermissions?.let { "Linux udev rule" },
).joinToString(" · ")

@Composable
fun UsbSetupScreen(state: OpenIrState, hud: HudController) {
    var showDriver by remember { mutableStateOf(false) }
    SubPage(state, hud, "USB Driver & Access", { state.screen = Screen.SETTINGS }) {
        state.services.windowsDriver?.let { helper ->
            SubHint("Windows needs the WinUSB driver bound to the camera for the raw radiometric stream.")
            OutlinedButton({ showDriver = true }, shape = RoundedCornerShape(2.dp)) { Text("USB driver helper…") }
            if (showDriver) WindowsDriverDialog(helper, state) { showDriver = false }
        }
        state.services.installUsbPermissions?.let { install ->
            TextButton({ state.scope.launch { state.toast = runCatching { install() }.getOrElse { "Failed: ${it.message}" } } }, shape = RoundedCornerShape(2.dp)) { Text("Install USB permissions (Linux udev rule)") }
        }
    }
}

@Composable
fun HelpGuideScreen(state: OpenIrState, hud: HudController) {
    SubPage(state, hud, "Controls & Help Guide", { state.screen = Screen.SETTINGS }) {
        HelpGuide(onShowWelcome = { state.settings.welcomeSeen = false; state.screen = Screen.LIVE })
    }
}
