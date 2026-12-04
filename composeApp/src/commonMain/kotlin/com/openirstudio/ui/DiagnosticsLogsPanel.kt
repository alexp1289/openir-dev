package com.openirstudio.ui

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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.DiagnosticReports
import com.openirstudio.diag.OpenIrLogger
import com.openirstudio.diag.ReportStore
import com.openirstudio.diag.SavedReport
import com.openirstudio.diag.SaveOutcome
import com.openirstudio.diag.buildSessionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock

private val RecRed = Color(0xFFC62828)
private val StartGreen = Color(0xFF2E7D32)
private val EndRed = Color(0xFFC62828)

/** One saved report in the list. */
private class SavedLog(val report: SavedReport, val stamp: String, val preview: String) { val fileName get() = report.fileName }

private suspend fun loadSaved(store: ReportStore?): List<SavedLog> = withContext(Dispatchers.Default) {
    store?.listReports().orEmpty()
        .sortedWith(compareByDescending<SavedReport> { DiagnosticReports.stampOfFileName(it.fileName) ?: it.fileName }.thenBy { it.category })
        .map { r -> SavedLog(r, DiagnosticReports.stampOfFileName(r.fileName) ?: r.fileName, DiagnosticReports.extractDescription(store?.readReport(r).orEmpty()).take(160)) }
}

/** Session header snapshot for a manual capture: platform, camera + driver, capabilities, attached USB devices, per-camera saved settings. */
internal fun captureHeader(state: StudioState): List<String> {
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
    )
}

private fun fmtElapsed(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${(s / 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}" }

/** Debug Logs content: Capture a Log (reproducible), Save Background Log (one-off) and the Saved Logs list. */
@Composable
fun DiagnosticsLogsPanel(state: StudioState) {
    val store = state.services.reportStore
    val cap by OpenIrLogger.captureState.collectAsState()
    val pending by OpenIrLogger.pendingCapture.collectAsState()
    val clipboard = LocalClipboardManager.current
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    var saved by remember { mutableStateOf(emptyList<SavedLog>()) }
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    var description by remember { mutableStateOf("") }
    var backgroundDescription by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<SavedLog?>(null) }

    suspend fun refresh() { saved = loadSaved(store) }
    LaunchedEffect(store, cap.active, pending) { refresh() }
    LaunchedEffect(cap.active) { while (cap.active) { now = Clock.System.now().toEpochMilliseconds(); delay(1000) } }

    if (store == null) {
        Text("Diagnostic logs are not available on this platform.", fontSize = 13.sp, color = sub)
        return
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
                    description = ""
                    if (OpenIrLogger.startCapture(captureHeader(state))) state.toast = "Recording log"
                }, Modifier.padding(top = 10.dp).fillMaxWidth(), shape = RoundedCornerShape(2.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = StartGreen, contentColor = Color.White)) { Text("Start Log", color = Color.White, fontWeight = FontWeight.Bold) }
            } else {
                Text("Recording continues if the app is paused (for example by the Android USB permission dialog) or while you switch screens. Tap End Log when done.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = sub)
                Row(Modifier.padding(top = 10.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button({ OpenIrLogger.endCapture() }, Modifier.weight(1f), shape = RoundedCornerShape(2.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EndRed, contentColor = Color.White)) { Text("End Log", color = Color.White, fontWeight = FontWeight.Bold) }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmtElapsed(now - cap.startedAtMs), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = RecRed)
                        Text("${cap.eventCount} events", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = sub)
                    }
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
                        is SaveOutcome.Saved -> { backgroundDescription = ""; "Saved ${outcome.fileName}" }
                        is SaveOutcome.Failed -> outcome.message
                        else -> null
                    }
                    refresh()
                }
            }, Modifier.padding(top = 10.dp).fillMaxWidth(), enabled = backgroundDescription.isNotBlank(), shape = RoundedCornerShape(2.dp)) { Text("Save Background Log") }
        }
    }

    Text("Records USB & driver activity only \u2014 never images or personal data.", Modifier.padding(top = 6.dp), fontSize = 12.sp, color = sub)

    Text("Saved Logs", Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleMedium)
    Text("Saved to ${store.describeReportLocation()}", fontSize = 12.sp, color = sub)
    if (saved.isEmpty()) Text("No saved logs yet. Crashes and errors are saved here automatically.", Modifier.padding(vertical = 8.dp), fontSize = 13.sp, color = sub)
    saved.forEach { log ->
        Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(log.stamp, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text(log.report.category.label, fontSize = 11.sp, color = sub,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(2.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
                }
                Text(log.fileName, fontSize = 11.sp, color = sub)
                if (log.preview.isNotBlank()) Text(log.preview, Modifier.padding(top = 4.dp), fontSize = 13.sp, maxLines = 3)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        state.scope.launch {
                            val text = withContext(Dispatchers.Default) { store.readReport(log.report) }
                            if (text == null) state.toast = "Could not read ${log.fileName}" else { clipboard.setText(AnnotatedString(text)); state.toast = "Copied. Paste it into Claude" }
                        }
                    }, shape = RoundedCornerShape(2.dp)) { Text("Copy") }
                    TextButton({ state.toast = store.shareReport(log.report, "OpenIR log ${log.stamp}") }, shape = RoundedCornerShape(2.dp)) { Text("Export / Share") }
                    TextButton({ deleteTarget = log }, shape = RoundedCornerShape(2.dp)) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    // Step 2: End Log opens this; a blank description keeps Save Log disabled. There is no outside-tap dismissal, so a capture is never lost by accident.
    pending?.let { frozen ->
        AlertDialog(
            onDismissRequest = {}, shape = RoundedCornerShape(4.dp),
            title = { Text("Save Diagnostic Log") },
            text = {
                Column {
                    Text("${frozen.entries.size} events captured over ${(frozen.endedAtMs - frozen.startedAtMs) / 1000} s.", fontSize = 12.sp, color = sub)
                    OutlinedTextField(
                        description, { description = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                        label = { Text("Description (required)") },
                        placeholder = { Text("Describe what happened or what you were testing...") },
                        minLines = 3, maxLines = 6,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                }
            },
            confirmButton = {
                TextButton({
                    state.scope.launch {
                        val outcome = withContext(Dispatchers.Default) { OpenIrLogger.saveCapture(frozen, description) }
                        state.toast = when (outcome) {
                            is SaveOutcome.Saved -> { description = ""; "Saved ${outcome.fileName}" }
                            SaveOutcome.DescriptionRequired -> "Enter a description first"
                            is SaveOutcome.Failed -> outcome.message
                        }
                    }
                }, enabled = description.isNotBlank(), shape = RoundedCornerShape(2.dp)) { Text("Save Log") }
            },
            dismissButton = { TextButton({ OpenIrLogger.discardPending(); description = ""; state.toast = "Log discarded" }, shape = RoundedCornerShape(2.dp)) { Text("Discard") } },
        )
    }

    deleteTarget?.let { t ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null }, shape = RoundedCornerShape(4.dp),
            title = { Text("Delete log?") }, text = { Text(t.fileName) },
            confirmButton = { TextButton({ store.deleteReport(t.report); deleteTarget = null; state.scope.launch { refresh() } }, shape = RoundedCornerShape(2.dp)) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleteTarget = null }, shape = RoundedCornerShape(2.dp)) { Text("Cancel") } },
        )
    }
}
