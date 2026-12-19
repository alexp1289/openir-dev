package com.openir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.device.CameraDriverRegistry
import com.openir.diag.DiagnosticLogger
import com.openir.platform.FileKind
import com.openir.diag.OpenIrLogger
import com.openir.diag.ReportCategory
import com.openir.diag.SaveOutcome
import com.openir.diag.buildSessionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val StartGreen = Color(0xFF2E7D32)
private val EndRed = Color(0xFFC62828)

/** Session header snapshot for a manual capture: platform, camera + driver, capabilities, attached USB devices, per-camera saved settings. */
internal fun captureHeader(state: OpenIrState): List<String> {
    val status = state.camera.status.value
    val profile = status.profile
    val details = state.camera.cameraDetails.value
    val usb = runCatching { state.services.usb.listDevices() }.getOrDefault(emptyList())
        .map { "${it.vidPid} ${it.displayName}" + if (CameraDriverRegistry.Default.profileFor(it.vendorId, it.productId) != null) " (supported)" else "" }
    return buildSessionHeader(
        environment = runCatching { DiagnosticLogger.headerProvider() }.getOrDefault(emptyList()),
        cameraStatus = status::class.simpleName + (details?.let { " / ${it.connectionState.label}" } ?: ""),
        driverId = profile?.let { CameraDriverRegistry.Default.factoryFor(it)?.id },
        modelName = profile?.displayName,
        capabilities = profile?.capabilities?.summary.orEmpty(),
        usbDevices = usb,
        savedSettings = runCatching { state.settings.savedSettingsForActiveCamera() }.getOrDefault(emptyList()),
        simulated = profile?.isSimulated == true,
        display = state.displayDiagnosticLine(),
        hudMode = hudModeHeaderLines(state.activeHudMode),
    )
}

/** Debug Logs content: Capture a Log (reproducible), Save Background Log (one-off) and the Saved Logs list. */
@Composable
fun DiagnosticsLogsPanel(state: OpenIrState) {
    val store = state.services.reportStore
    val cap by OpenIrLogger.captureState.collectAsState()
    val pending by OpenIrLogger.pendingCapture.collectAsState()
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    var backgroundDescription by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }

    if (store == null) {
        Text("Diagnostic logs are not available on this platform.", fontSize = 13.sp, color = sub)
        return
    }

    // HUD selection: two mutually exclusive toggles, locked while a log is recording. Selecting a HUD never starts or stops logging.
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp)) {
            Text("HUD for Logs", style = MaterialTheme.typography.titleMedium)
            hudToggles(state.selectedHudMode, cap.active).forEach { t ->
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t.mode.label, Modifier.weight(1f), fontSize = 14.sp, color = if (t.enabled) MaterialTheme.colorScheme.onSurface else sub)
                    Switch(t.on, { state.setHudMode(t.mode) }, enabled = t.enabled)
                }
            }
            Text(if (cap.active) HUD_LOCKED_NOTE else HUD_FREE_NOTE, Modifier.padding(top = 6.dp), fontSize = 12.sp, color = sub)
        }
    }

    // Scenario A: reproducible issue.
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp)) {
            Text("Capture a Log", style = MaterialTheme.typography.titleMedium)
            Text("Use this if you can make the issue happen on demand.", Modifier.padding(top = 2.dp), fontSize = 13.sp, color = sub)
            if (!cap.active) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("1. Tap Start Log.", fontSize = 13.sp)
                    Text("2. Reproduce the issue (plug in camera, grant USB access, etc.).", fontSize = 13.sp)
                    Text("3. Tap End Log to describe what happened and save.", fontSize = 13.sp)
                }
                Button({
                    if (state.startLogCapture(captureHeader(state))) { state.toast = "Recording log"; state.screen = Screen.LIVE } // straight to the live feed + Diagnostic HUD
                }, Modifier.padding(top = 10.dp).fillMaxWidth(), shape = RoundedCornerShape(2.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = StartGreen, contentColor = Color.White)) { Text("Start Log", color = Color.White, fontWeight = FontWeight.Bold) }
            } else {
                Text("Recording continues if the app is paused (for example by the Android USB permission dialog) or while you switch screens. Tap End Log when done.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = sub)
                Row(Modifier.padding(top = 10.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button({ state.endLogAndDescribe() }, Modifier.weight(1f), shape = RoundedCornerShape(2.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EndRed, contentColor = Color.White)) { Text("End Log", color = Color.White, fontWeight = FontWeight.Bold) }
                    Text("${cap.eventCount} events", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = sub) // elapsed timer lives on the Diagnostic HUD
                }
            }
        }
    }

    // Scenario B: random / one-off issue.
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp)) {
            Text("Save Background Log", style = MaterialTheme.typography.titleMedium)
            Text("OpenIR continuously records background USB and driver activity. Use this if an issue just happened unexpectedly and you can't reliably reproduce it.", Modifier.padding(top = 2.dp), fontSize = 13.sp, color = sub)
            OutlinedTextField(
                backgroundDescription, { backgroundDescription = it }, Modifier.fillMaxWidth().padding(top = 10.dp),
                label = { Text("Describe what happened (required)") },
                minLines = 3, maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            Button({
                val desc = backgroundDescription
                state.scope.launch {
                    val header = captureHeader(state)
                    val outcome = withContext(Dispatchers.Default) { OpenIrLogger.saveBackground(desc, header) }
                    state.toast = when (outcome) {
                        is SaveOutcome.Saved -> { backgroundDescription = ""; "Saved to ${ReportCategory.BACKGROUND.dir}/${outcome.fileName}" }
                        is SaveOutcome.Failed -> outcome.message
                        else -> null
                    }
                }
            }, Modifier.padding(top = 10.dp).fillMaxWidth(), enabled = backgroundDescription.isNotBlank(), shape = RoundedCornerShape(2.dp)) { Text("Save Background Log") }
        }
    }

    // Footer: privacy note, folder, and folder utilities. Individual files are browsed through the system file manager.
    Text("Records USB and driver activity only\u2014never images or personal data.", Modifier.padding(top = 10.dp), fontSize = 12.sp, color = sub)
    Text("Saved to ${store.describeReportLocation()}", Modifier.padding(top = 2.dp), fontSize = 12.sp, color = sub)
    Text("Manual/, Background/, and Crashes/ subfolders", fontSize = 12.sp, color = sub)
    OutlinedButton({ openSaveFolder(state, FileKind.DIAGNOSTICS_LOGS) }, Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(2.dp)) { Text("Open Save Folder", maxLines = 1) }
    OutlinedButton({ confirmClear = true }, Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(2.dp)) { Text("Clear All Logs", maxLines = 1) }

    // An ended capture that was not saved stays staged; offer a way back to the description step.
    pending?.let { frozen ->
        Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(14.dp)) {
                Text("Unsaved Log", style = MaterialTheme.typography.titleMedium)
                Text("${frozen.entries.size} events are staged and waiting for a description.", Modifier.padding(top = 2.dp), fontSize = 13.sp, color = sub)
                Button({ state.screen = Screen.DESCRIBE_LOG }, Modifier.padding(top = 10.dp).fillMaxWidth(), shape = RoundedCornerShape(2.dp)) { Text("Describe & Save Log") }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false }, shape = RoundedCornerShape(4.dp),
            title = { Text("Clear All Logs?") },
            text = { Text("This permanently deletes every saved log in Manual/, Background/, and Crashes/, and clears the in-memory background log. This cannot be undone.") },
            confirmButton = {
                TextButton({
                    confirmClear = false
                    state.scope.launch {
                        val n = withContext(Dispatchers.Default) { clearAllLogs(store) }
                        state.toast = if (n == 0) "No log files to clear" else "Cleared $n log file" + if (n == 1) "" else "s"
                    }
                }, shape = RoundedCornerShape(2.dp)) { Text("Clear All Logs", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirmClear = false }, shape = RoundedCornerShape(2.dp)) { Text("Cancel") } },
        )
    }
}

/** Deletes every saved log (all subfolders and legacy files) and empties the in-memory background buffer; returns the number of files removed. */
private fun clearAllLogs(store: com.openir.diag.ReportStore): Int {
    val n = store.clearReports()
    OpenIrLogger.clearBackground()
    return n
}

/** Guidance shown above the description field; pure data so tests can pin the required topics. */
internal val DescribeLogGuidance = listOf(
    "List each subject in order: Subject #1, Subject #2, and so on.",
    "Say which gain mode you started in and when you switched (High / Low).",
    "Note every manual NUC tap and roughly when it happened.",
    "Describe the test conditions: target, distance, ambient temperature, anything unusual.",
)

/** Dedicated Describe a Log step: the ended capture stays staged until Save Log succeeds or the user explicitly discards it. */
@Composable
fun DescribeLogScreen(state: OpenIrState, hud: HudController) {
    val frozen by OpenIrLogger.pendingCapture.collectAsState()
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    var description by remember { mutableStateOf("") }
    SubPage(state, hud, "Describe a Log", { state.screen = Screen.LIVE }) {
        val cap = frozen
        if (cap == null) {
            Text("No log is waiting for a description.", fontSize = 13.sp, color = sub)
            OutlinedButton({ state.screen = Screen.LIVE }, Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(2.dp)) { Text("Back to Camera") }
            return@SubPage
        }
        Text("${cap.entries.size} events captured over ${(cap.endedAtMs - cap.startedAtMs) / 1000} s.", fontSize = 13.sp, color = sub)
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DescribeLogGuidance.forEach { Text("\u2022 $it", fontSize = 13.sp) }
        }
        OutlinedTextField(
            description, { description = it }, Modifier.fillMaxWidth().padding(top = 10.dp),
            label = { Text("Description (required)") },
            placeholder = { Text("Subject #1: …\nSubject #2: …") },
            minLines = 5, maxLines = 12,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        Button({
            state.scope.launch {
                val outcome = withContext(Dispatchers.Default) { OpenIrLogger.saveCapture(cap, description) }
                when (outcome) {
                    is SaveOutcome.Saved -> { description = ""; state.toast = "Saved to ${ReportCategory.MANUAL.dir}/${outcome.fileName}"; state.screen = Screen.LIVE }
                    SaveOutcome.DescriptionRequired -> state.toast = "Enter a description first"
                    is SaveOutcome.Failed -> state.toast = outcome.message
                }
            }
        }, Modifier.padding(top = 10.dp).fillMaxWidth(), enabled = description.isNotBlank(), shape = RoundedCornerShape(2.dp)) { Text("Save Log") }
        OutlinedButton({ OpenIrLogger.discardPending(); description = ""; state.toast = "Log discarded"; state.screen = Screen.LIVE },
            Modifier.padding(top = 8.dp).fillMaxWidth(), shape = RoundedCornerShape(2.dp)) { Text("Discard Log") }
        Text("Back keeps the log staged; find it again under Settings \u2192 Diagnostics & Logs \u2192 Debug Logs.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = sub)
    }
}
