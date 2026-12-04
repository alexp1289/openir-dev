package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import com.openirstudio.diag.OpenIrLogger
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.diag.DiagnosticInput
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.UsbDeviceInfo
import com.openirstudio.diag.buildUsbReport
import com.openirstudio.diag.describeEndpoint
import com.openirstudio.diag.describeInterface
import com.openirstudio.diag.driverState
import com.openirstudio.diag.hex2
import com.openirstudio.diag.matchBadge
import com.openirstudio.diag.matchedProfile
import com.openirstudio.platform.FileKind
import com.openirstudio.platform.SaveResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-width navigation card in the Settings style (title + subtitle + chevron). */
@Composable
internal fun NavCard(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onClick), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Solid full-screen sub-page: top bar with a back arrow, optional trailing action, scrolling or fixed content. */
@Composable
internal fun SubPage(
    state: StudioState, hud: HudController, title: String, onBack: () -> Unit,
    action: (@Composable () -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) { // header paints edge-to-edge; content below applies its own insets
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!state.services.capabilities.systemBack) TextButton(onBack, shape = RoundedCornerShape(2.dp)) { Text("←", fontSize = 20.sp) }
                    Text(title, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                    LogCapturePill(Modifier.padding(end = 6.dp))
                    action?.invoke()
                }
                HorizontalDivider()
                Column(Modifier.weight(1f).fillMaxWidth().then(if (bottom == null) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else Modifier).verticalScroll(rememberScrollState())) { // full-width scroll surface: margins scroll too
                    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 16.dp, vertical = 12.dp), content = content)
                }
                if (bottom != null) {
                    HorizontalDivider()
                    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(horizontal = 16.dp, vertical = 10.dp), content = bottom)
                }
            }
        }
        Toast(state.toast, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 80.dp, start = 16.dp, end = 16.dp))
    }
}

/** Opens the given diagnostics folder via the same helper as the HUD Files button; toasts the full path on failure. */
private fun openSaveFolder(state: StudioState, kind: FileKind) {
    val s = state.settings
    val storage = state.services.storage
    // diagnostics/ first, then the parent save folder, then a toast with the full path.
    if (!storage.openFolder(s.photoFolder, kind, s.separateFolders) && !storage.openFolder(s.photoFolder, FileKind.PHOTO, s.separateFolders))
        state.toast = "No file manager found. Files are in " + saveFolderPath(state, kind)
}

private fun saveFolderPath(state: StudioState, kind: FileKind): String {
    val s = state.settings
    return state.services.storage.describe(s.photoFolder, kind, s.separateFolders)
}

@Composable
fun DiagnosticsScreen(state: StudioState, hud: HudController) {
    SubPage(state, hud, "Diagnostics & Logs", { state.screen = Screen.SETTINGS }) {
        val logCapture by OpenIrLogger.captureState.collectAsState()
        if (logCapture.active) Text("\u25cf REC LOG \u00b7 recording (${logCapture.eventCount} events)", Modifier.padding(vertical = 4.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFD32F2F))
        NavCard("Debug Logs", "Capture a log, save a background log, or send saved logs") { state.screen = Screen.DEBUG_LOGS }
        NavCard("USB IR Camera Info", "Inspect attached USB thermal cameras & export descriptors") { state.screen = Screen.USB_INFO }
    }
}

/** Share / clear the timestamped debug logs. Logs never contain images, thermal data or personal data. */
@Composable
fun DebugLogsScreen(state: StudioState, hud: HudController) {
    val store = state.services.logStore
    var issueDescription by remember { mutableStateOf("") }
    SubPage(state, hud, "Debug Logs", { state.screen = Screen.DIAGNOSTICS }) {
        DiagnosticsLogsPanel(state)
        if (store == null) {
            Text("Debug logging is not available on this platform.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SubPage
        }
        Text("Share Debug Log", Modifier.padding(top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
        Text("OpenIR keeps a small text log (app version, phone model, USB camera IDs and errors; never photos, thermal images or personal data) in ${saveFolderPath(state, FileKind.DIAGNOSTICS_LOGS)}. Send it if something isn't working.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
        OutlinedTextField(
            value = issueDescription, onValueChange = { issueDescription = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Describe the issue (required)") },
            placeholder = { Text("What happened? (e.g., stream freezes on High Gain, camera not detected)") },
            supportingText = { Text("Enter a brief description of the issue to enable export") },
            minLines = 3, maxLines = 5,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        Text("Saved to ${saveFolderPath(state, FileKind.DIAGNOSTICS_LOGS)} as OpenIR_Log_YYYY-MM-DD_HH-mm-ss.txt",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                DiagnosticLogger.i("Diag", "Generate & Share Debug Log requested")
                DiagnosticLogger.logUserIssueDescription(issueDescription)
                val file = DiagnosticLogger.currentFileName
                state.toast = if (file == null) "No debug log yet" else store.share(file, "OpenIR Debug Log")
                issueDescription = ""
            }, enabled = DiagnosticInput.isIssueDescriptionValid(issueDescription), shape = RoundedCornerShape(2.dp)) { Text("Generate & Share Debug Log") }
            OutlinedButton({
                issueDescription = ""
                val n = DiagnosticLogger.clear()
                state.toast = if (n == 0) "No log files to clear" else "Cleared $n log file" + if (n == 1) "" else "s"
            }, shape = RoundedCornerShape(2.dp)) { Text("Clear Logs") }
        }
        OutlinedButton({ openSaveFolder(state, FileKind.DIAGNOSTICS_LOGS) }, Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(2.dp)) { Text("Open Save Folder", maxLines = 1) }
    }
}

@Composable
fun UsbInfoScreen(state: StudioState, hud: HudController) {
    val inspector = state.services.usbInspector
    var devices by remember { mutableStateOf<List<UsbDeviceInfo>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var cameraMakeModel by remember { mutableStateOf("") }
    fun rescan() { devices = runCatching { inspector?.scan() }.getOrNull() ?: emptyList() }
    // Live updates: attach / detach / permission broadcasts are only listened to while this page is open.
    DisposableEffect(inspector) {
        rescan()
        val stop = inspector?.watch { rescan() }
        onDispose { stop?.invoke() }
    }
    val camStatus by state.camera.status.collectAsState()
    val lastError by state.camera.lastError.collectAsState()
    val live = inspector?.liveInspection == true

    fun generate() {
        if (busy || !DiagnosticInput.isCameraMakeModelValid(cameraMakeModel)) return
        val makeModel = cameraMakeModel.trim()
        busy = true
        state.scope.launch {
            try {
                val s = state.settings
                val scanned = withContext(Dispatchers.Default) {
                    // Raw descriptors are read from the OS cache only for devices we already have permission for.
                    val list = runCatching { inspector?.scan() }.getOrNull() ?: emptyList()
                    list.map { d -> if (d.hasPermission && inspector != null) d.withRaw(runCatching { inspector.rawDescriptors(d) }.getOrNull()) else d }
                }
                val env = runCatching { DiagnosticLogger.headerProvider() }.getOrDefault(emptyList())
                val hostLine = inspector?.hostSupportLine() ?: "USB host: not inspected on this platform"
                val text = buildUsbReport(env, hostLine, live, scanned, camStatus, lastError, makeModel)
                val name = timestampName().replace("OpenIR_", "OpenIR_USB_IR_Camera_") + ".txt"
                val res = state.services.storage.write(s.photoFolder, FileKind.DIAGNOSTICS_USB, name, "text/plain", text.encodeToByteArray(), s.separateFolders)
                state.toast = when (res) {
                    is SaveResult.Saved -> {
                        DiagnosticLogger.i("USB", "Exported USB IR camera report for \"$makeModel\" (${scanned.size} device${if (scanned.size == 1) "" else "s"}) to $name")
                        res.description
                    }
                    is SaveResult.Failed -> { DiagnosticLogger.e("USB", "USB IR camera report export failed: ${res.message}"); res.message }
                }
                if (res is SaveResult.Saved && inspector?.canShare == true) {
                    inspector.share(name, text.encodeToByteArray(), "OpenIR USB IR Camera Info")?.let { state.toast = it }
                }
                cameraMakeModel = ""
            } finally { busy = false }
        }
    }

    SubPage(
        state, hud, "USB IR Camera Info", { state.screen = Screen.DIAGNOSTICS },
        action = { if (live) TextButton({ rescan() }, shape = RoundedCornerShape(2.dp)) { Text("Rescan") } },
        bottom = {
            OutlinedTextField(
                value = cameraMakeModel, onValueChange = { cameraMakeModel = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                label = { Text("Camera make & model (required)") },
                placeholder = { Text("e.g., Thermal Master P1, Topdon TC001, Infiray P2 Pro") },
                supportingText = { Text("Enter the brand and model printed on your thermal camera to enable export") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            )
            OutlinedButton(::generate, Modifier.fillMaxWidth(), enabled = !busy && DiagnosticInput.isCameraMakeModelValid(cameraMakeModel), shape = RoundedCornerShape(2.dp)) { Text("Generate & Share USB IR Camera Info") }
            Text("Saved to ${saveFolderPath(state, FileKind.DIAGNOSTICS_USB)} as OpenIR_USB_IR_Camera_YYYY-MM-DD_HH-mm-ss.txt",
                Modifier.padding(top = 6.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton({ openSaveFolder(state, FileKind.DIAGNOSTICS_USB) }, Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(2.dp)) { Text("Open Save Folder", maxLines = 1) }
        },
    ) {
        Text("This tool reads your thermal camera's USB hardware descriptors so we can add support for unsupported USB IR cameras in OpenIR. Connect your camera, enter its make and model below, and generate the report to share with the developer.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
        when {
            !live -> Text("Live USB IR camera inspection is only available on Android", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            devices.isEmpty() -> Text("No USB IR camera detected — connect your thermal camera and check your OTG adapter or cable", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> devices.forEach { d -> UsbDeviceCard(d, driverState(d, camStatus, lastError), onGrant = { inspector?.requestPermission(d) { rescan() } }) }
        }
    }
}

private fun UsbDeviceInfo.withRaw(raw: ByteArray?) = UsbDeviceInfo(
    deviceName, vendorId, productId, productName, manufacturerName, version,
    deviceClass, deviceSubclass, deviceProtocol, hasPermission, configurations, raw,
)

@Composable
private fun UsbDeviceCard(d: UsbDeviceInfo, driver: String, onGrant: () -> Unit) {
    var expanded by remember(d.deviceName) { mutableStateOf(false) }
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp)) {
            Text(d.title, style = MaterialTheme.typography.titleMedium)
            Text("VID:PID ${d.vidPid} · version ${d.version ?: "unknown"}", fontSize = 12.sp, color = sub)
            Text("Class ${hex2(d.deviceClass)} · subclass ${hex2(d.deviceSubclass)} · protocol ${hex2(d.deviceProtocol)}", fontSize = 12.sp, color = sub)
            val matched = matchedProfile(d) != null
            Text(matchBadge(d), Modifier.padding(top = 6.dp), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (matched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text("USB permission: ${if (d.hasPermission) "granted" else "not granted"}", fontSize = 12.sp, color = sub)
            Text("Driver: $driver", fontSize = 12.sp, color = sub)
            if (!d.hasPermission) OutlinedButton(onGrant, Modifier.padding(top = 6.dp), shape = RoundedCornerShape(2.dp)) { Text("Grant USB Permission") }
            TextButton({ expanded = !expanded }, shape = RoundedCornerShape(2.dp)) { Text(if (expanded) "Hide configurations & endpoints" else "Show configurations & endpoints") }
            if (expanded) Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                d.configurations.forEach { c ->
                    Text("Configuration ${c.id}${c.name?.let { " \"$it\"" } ?: ""} · ${c.maxPowerMa} mA", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    c.interfaces.forEach { itf ->
                        Text(describeInterface(itf), Modifier.padding(start = 8.dp, top = 2.dp), fontSize = 12.sp)
                        itf.endpoints.forEach { Text(describeEndpoint(it), Modifier.padding(start = 20.dp), fontSize = 11.sp, color = sub) }
                    }
                }
                if (d.configurations.isEmpty()) Text("No configurations reported.", fontSize = 12.sp, color = sub)
            }
        }
    }
}
