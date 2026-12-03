package com.openirstudio.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
fun SettingsDialog(state: StudioState, hud: HudController, onClose: () -> Unit, onPickPhoto: () -> Unit, onPickVideo: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val s = state.settings
    val caps = state.services.capabilities
    val storage = state.services.storage
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClose, shape = RoundedCornerShape(2.dp)) { Text("← Back") }
                Text("Settings", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(onClose, shape = RoundedCornerShape(2.dp)) { Text("Done") }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Section("Appearance")
                ChoiceRow(ThemeMode.entries, s.themeMode, { it.label }) { s.themeMode = it }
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
                Text("Auto-hide controls after", fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(HudTimeout.entries, s.hudTimeout, { it.label }) { s.hudTimeout = it }

                Section("Image quality")
                Text("Temporal denoising averages recent frames (motion-gated, no ghosting) to reveal faint heat signatures. Off keeps the raw 25 Hz zero-latency view.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                ChoiceRow(com.openirstudio.core.DenoiseMode.entries, s.denoise, { it.label }) { s.denoise = it }

                Section("Video recording")
                SwitchRow("Draw HUD overlays + scale bar in video", s.recordOverlay) { s.recordOverlay = it }
                SwitchRow("Also save synchronized radiometric stream (.oirs)", s.recordRadiometric) { s.recordRadiometric = it }

                Section("Photos & storage")
                SwitchRow("Draw overlays + scale bar on photos", s.snapshotOverlays) { s.snapshotOverlays = it }
                SwitchRow("Also save raw 16-bit sidecar (.oir)", s.saveRawSidecar) { s.saveRawSidecar = it }
                SwitchRow("Separate photo and video folders", s.separateFolders) { s.separateFolders = it }
                FolderRow(if (s.separateFolders) "Photo folder" else "Save folder", storage.describe(s.photoFolder, FileKind.PHOTO, s.separateFolders), onPickPhoto) { s.photoFolder = null }
                if (s.separateFolders) FolderRow("Video folder", storage.describe(s.videoFolder, FileKind.VIDEO, s.separateFolders), onPickVideo) { s.videoFolder = null }

                state.services.allFilesAccess?.let { access ->
                    Text(if (state.allFilesGranted) "All Files Access: granted. Default folder is the root /OpenIR." else "All Files Access: not granted. Saving to Pictures/OpenIR.",
                        Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!state.allFilesGranted) OutlinedButton(access::request, shape = RoundedCornerShape(2.dp)) { Text("Grant All Files Access") }
                }
                state.services.installUsbPermissions?.let { install ->
                    Section("USB access")
                    TextButton({ state.scope.launch { state.toast = runCatching { install() }.getOrElse { "Failed: ${it.message}" } } }, shape = RoundedCornerShape(2.dp)) { Text("Install USB permissions (Linux udev rule)") }
                }
                HorizontalDivider(Modifier.padding(top = 12.dp))
                Text("Open IR Studio is fully offline: no accounts, cloud sync or telemetry.", Modifier.padding(top = 8.dp, bottom = 16.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            OutlinedButton(onPick, shape = RoundedCornerShape(2.dp)) { Text("Choose…") }
            TextButton(onReset, shape = RoundedCornerShape(2.dp)) { Text("Use default") }
        }
    }
}
