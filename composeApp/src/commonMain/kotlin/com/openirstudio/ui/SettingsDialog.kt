package com.openirstudio.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import com.openirstudio.platform.FileKind
import com.openirstudio.settings.HudTimeout
import com.openirstudio.settings.ScalingMode
import com.openirstudio.settings.ThemeMode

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
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected == o, { onSelect(o) }, { Text(label(o)) }) }
    }
}

@Composable
fun SettingsDialog(state: StudioState, hud: HudController, onClose: () -> Unit, onPickPhoto: () -> Unit, onPickVideo: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val s = state.settings
    val caps = state.services.capabilities
    val storage = state.services.storage
    Dialog(onDismissRequest = onClose) {
        Surface(Modifier.widthIn(max = 520.dp).heightIn(max = 640.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp) {
            Column(Modifier.padding(24.dp)) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Section("Appearance")
                    ChoiceRow(ThemeMode.entries, s.themeMode, { it.label }) { s.themeMode = it }
                    if (caps.dynamicColor) SwitchRow("Material You dynamic color", s.dynamicColor) { s.dynamicColor = it }
                    if (caps.brightnessBoost) SwitchRow("Boost brightness while live", s.brightnessBoost) { s.brightnessBoost = it }

                    Section("Display")
                    ChoiceRow(ScalingMode.entries, s.scalingMode, { it.label }) { s.scalingMode = it }
                    SwitchRow("Precise temperature (0.1°)", s.preciseDecimals) { s.preciseDecimals = it }
                    SwitchRow("Temperature scale bar", s.showScaleBar) { s.showScaleBar = it }
                    SwitchRow("Center spot", s.showCenterSpot) { s.showCenterSpot = it }
                    SwitchRow("Auto hot spot", s.showHotSpot) { s.showHotSpot = it }
                    SwitchRow("Auto cold spot", s.showColdSpot) { s.showColdSpot = it }
                    Text("Tap the image to place spot S1; long-press to remove it.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                    Section("Controls")
                    Text("Auto-hide controls after", fontSize = 13.sp)
                    ChoiceRow(HudTimeout.entries, s.hudTimeout, { it.label }) { s.hudTimeout = it }

                    Section("Photos & storage")
                    SwitchRow("Draw overlays + scale bar on photos", s.snapshotOverlays) { s.snapshotOverlays = it }
                    SwitchRow("Also save raw 16-bit sidecar (.oir)", s.saveRawSidecar) { s.saveRawSidecar = it }
                    SwitchRow("Separate photo and video folders", s.separateFolders) { s.separateFolders = it }
                    FolderRow(if (s.separateFolders) "Photo folder" else "Save folder", storage.describe(s.photoFolder, FileKind.PHOTO), onPickPhoto) { s.photoFolder = null }
                    if (s.separateFolders) FolderRow("Video folder", storage.describe(s.videoFolder, FileKind.VIDEO), onPickVideo) { s.videoFolder = null }

                    state.services.installUsbPermissions?.let { install ->
                        Section("USB access")
                        TextButton({ state.scope.launch { state.toast = runCatching { install() }.getOrElse { "Failed: ${it.message}" } } }) { Text("Install USB permissions (Linux udev rule)") }
                    }
                    HorizontalDivider(Modifier.padding(top = 12.dp))
                    Text("Open IR Studio is fully offline: no accounts, cloud sync or telemetry.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) { TextButton(onClose) { Text("Done") } }
            }
        }
    }
}

@Composable
private fun FolderRow(title: String, path: String, onPick: () -> Unit, onReset: () -> Unit) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, fontSize = 13.sp)
        Text(path, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onPick) { Text("Choose…") }
            TextButton(onReset) { Text("Use default") }
        }
    }
}
