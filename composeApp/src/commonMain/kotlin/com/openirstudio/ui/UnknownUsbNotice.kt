package com.openirstudio.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.device.UsbDeviceDescriptor
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.buildUnknownDeviceReport
import com.openirstudio.diag.buildUsbReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Non-intrusive Settings notice for attached USB video / imaging devices that no registered driver recognises. One tap copies a
 * diagnostic report (VID:PID, name, interface classes, and the full descriptor dump where the platform allows it) to the clipboard.
 */
@Composable
fun UnknownUsbNotice(state: StudioState) {
    val devices by state.camera.unrecognizedDevices.collectAsState()
    val clipboard = LocalClipboardManager.current
    val camStatus by state.camera.status.collectAsState()
    val lastError by state.camera.lastError.collectAsState()
    devices.forEach { d ->
        Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(12.dp)) {
                Text("Unrecognized USB camera", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text("${d.displayName} · VID:PID ${d.vidPid}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text("OpenIR has no driver for this device yet. Copy its diagnostic report and share it so support can be added.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                OutlinedButton({
                    state.scope.launch {
                        val text = withContext(Dispatchers.Default) { usbReport(state, d, camStatus, lastError) }
                        clipboard.setText(AnnotatedString(text))
                        DiagnosticLogger.i("USB", "Copied diagnostic report for unrecognized device ${d.vidPid}")
                        state.toast = "USB diagnostic report copied"
                    }
                }, Modifier.padding(top = 6.dp), shape = RoundedCornerShape(2.dp)) { Text("Copy USB Diagnostic Report") }
            }
        }
    }
}

private fun usbReport(state: StudioState, d: UsbDeviceDescriptor, status: com.openirstudio.device.CameraStatus, lastError: String?): String {
    val env = runCatching { DiagnosticLogger.headerProvider() }.getOrDefault(emptyList())
    val inspector = state.services.usbInspector
    // Where the platform can inspect live devices (Android, desktop), include the full descriptor dump for this device.
    val full = inspector?.takeIf { it.liveInspection }?.let { i ->
        val match = runCatching { i.scan() }.getOrNull().orEmpty().filter { it.vendorId == d.vendorId && it.productId == d.productId }
            .map { m -> if (m.hasPermission) m.withRaw(runCatching { i.rawDescriptors(m) }.getOrNull()).withSerial(runCatching { i.serialNumber(m) }.getOrNull()) else m }
        if (match.isEmpty()) null else buildUsbReport(env, i.hostSupportLine(), true, match, status, lastError)
    }
    return buildUnknownDeviceReport(d, env, CameraDriverRegistry.Default.profiles) + (full?.let { "\n$it" } ?: "")
}
