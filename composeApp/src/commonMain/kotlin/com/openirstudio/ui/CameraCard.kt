package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.core.TempUnit
import com.openirstudio.device.CameraConnectionState
import com.openirstudio.device.ConnectedCameraDetails
import com.openirstudio.diag.hex4

private fun rangeSummary(d: ConnectedCameraDetails, unit: TempUnit): String =
    d.gainRanges.joinToString(" · ") { (g, r) -> "${unit.format(r.start, 0)} to ${unit.format(r.endInclusive, 0)}" + if (d.gainRanges.size > 1) " (${g.label})" else "" }

/** What the status dot shows: green only while a real camera streams, amber while it is detected / connecting, red otherwise. */
enum class CameraDot { CONNECTED, CHECKING, DISCONNECTED }

/** [details] state of the *physical* camera (null when none is attached, which includes plain Demo Mode). */
fun cameraDot(details: CameraConnectionState?): CameraDot = when (details) {
    CameraConnectionState.STREAMING -> CameraDot.CONNECTED
    CameraConnectionState.CONNECTING, CameraConnectionState.DETECTED -> CameraDot.CHECKING
    null -> CameraDot.DISCONNECTED
}

/** Title + subtitle of the card; always matches [cameraDot]. */
data class CameraHeadline(val title: String, val subtitle: String)

/** [demoMode]: Demo Mode is currently showing simulated frames (so an attached camera is not the active stream). */
fun cameraHeadline(d: ConnectedCameraDetails?, demoMode: Boolean): CameraHeadline = when (cameraDot(d?.connectionState)) {
    CameraDot.DISCONNECTED -> CameraHeadline(
        "No Camera Connected",
        "Plug in a supported thermal camera via USB. Until then OpenIR can show simulated heat in Demo Mode.",
    )
    CameraDot.CHECKING -> CameraHeadline(
        "Connecting to Camera...",
        "${d!!.modelName} · " + if (demoMode) "Paused in Demo Mode" else "Initializing stream",
    )
    CameraDot.CONNECTED -> CameraHeadline(
        "Connected to Camera",
        "${d!!.modelName} · ${d.resolutionLabel} · ${d.nativeFps} Hz · Tap for details",
    )
}

/**
 * Dot + wording for USB IR Camera Info. Green only while a supported camera is streaming; amber for any attached device
 * that is not (waiting for permission, connecting, supported but idle, or unrecognized and ready for inspection); red when none.
 * [streaming] is the physical camera's live details (null when none streams).
 */
fun usbInfoStatus(devices: List<com.openirstudio.diag.UsbDeviceInfo>, streaming: ConnectedCameraDetails?, permissionPrompt: Boolean): Pair<CameraDot, CameraHeadline> {
    if (devices.isEmpty()) return CameraDot.DISCONNECTED to CameraHeadline("No USB IR Camera Detected", "Connect your thermal camera and check your OTG adapter or cable.")
    val live = streaming?.takeIf { it.connectionState == CameraConnectionState.STREAMING }
        ?.let { s -> devices.firstOrNull { it.vendorId == s.vendorId && it.productId == s.productId } }
    if (live != null) return CameraDot.CONNECTED to CameraHeadline("Supported Camera Connected", "${streaming!!.modelName} · streaming · ${live.vidPid}")
    val waiting = if (permissionPrompt) devices.firstOrNull { !it.hasPermission } else null
    if (waiting != null) return CameraDot.CHECKING to CameraHeadline("Waiting for USB Permission", "${waiting.title} detected · grant USB permission to read its descriptors.")
    val known = devices.firstOrNull { com.openirstudio.diag.matchedProfile(it) != null }
    if (known != null) return CameraDot.CHECKING to CameraHeadline("Camera Detected", "${known.title} (${com.openirstudio.diag.matchBadge(known)}) · not streaming yet.")
    val first = devices.first()
    return CameraDot.CHECKING to CameraHeadline("Unrecognized USB Device Detected", "${first.title} · ${first.vidPid} · ready for descriptor inspection.")
}

private val DotGreen = Color(0xFF388E3C)
private val DotAmber = Color(0xFFF57C00)
private val DotRed = Color(0xFFD32F2F)

/**
 * The shared 3-state status card (red / amber / green dot on a rounded card) used at the top of Settings and of
 * USB IR Camera Info, so both screens look and behave identically.
 */
@Composable
fun CameraStatusCard(dot: CameraDot, title: String, subtitle: String, note: String? = null, trailing: String? = null, onClick: (() -> Unit)? = null) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 8.dp).clickable(enabled = onClick != null) { onClick?.invoke() },
        shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val color = when (dot) { CameraDot.CONNECTED -> DotGreen; CameraDot.CHECKING -> DotAmber; CameraDot.DISCONNECTED -> DotRed }
            Box(Modifier.size(12.dp).background(color, CircleShape))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (note != null) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            if (trailing != null) Text(trailing, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Status card at the very top of Settings. Everything shown is read from [com.openirstudio.device.CameraManager.cameraDetails],
 * which the active camera driver fills in, so it updates live on plug / unplug / swap. Tap for the full hardware view.
 */
@Composable
fun ConnectedCameraCard(state: StudioState) {
    val details by state.camera.cameraDetails.collectAsState()
    val lastError by state.camera.lastError.collectAsState()
    val demoMode by state.camera.demoMode.collectAsState()
    var open by remember { mutableStateOf(false) }
    val d = details
    val unit = state.settings.unit
    val h = cameraHeadline(d, demoMode)
    CameraStatusCard(
        dot = cameraDot(d?.connectionState), title = h.title, subtitle = h.subtitle,
        note = if (d != null && d.connectionState == CameraConnectionState.DETECTED && !lastError.isNullOrBlank()) "Last error: $lastError" else null,
        trailing = if (d != null) "Details ›" else null,
        onClick = if (d != null) ({ open = true }) else null,
    )
    if (open && d != null) CameraDetailsDialog(d, unit, lastError) { open = false }
}

@Composable
private fun CameraDetailsDialog(d: ConnectedCameraDetails, unit: TempUnit, lastError: String?, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose, shape = RoundedCornerShape(4.dp),
        title = { Text(d.modelName) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DetailGroup("Connection")
                DetailRow("Status", d.connectionState.label)
                DetailRow("Manufacturer", d.manufacturer)
                DetailRow("USB ID (VID:PID)", "${hex4(d.vendorId)}:${hex4(d.productId)}")
                DetailRow("Driver", d.driverName)
                DetailRow("Protocol", d.protocolName)
                DetailRow("Firmware", d.firmwareVersion ?: "Not reported by camera")
                DetailRow("Serial number", d.serialNumber ?: "Not reported by camera")
                if (!lastError.isNullOrBlank() && d.connectionState != CameraConnectionState.STREAMING) DetailRow("Last error", lastError)
                DetailGroup("Sensor")
                DetailRow("Native resolution", "${d.resolutionLabel} px (${d.width * d.height} pixels)")
                DetailRow("Aspect ratio", "${d.width}:${d.height}")
                DetailRow("Frame rate", "${d.nativeFps} Hz (one genuine frame every ${1000 / d.nativeFps} ms)")
                d.gainRanges.forEach { (g, r) -> DetailRow("${g.label} range", "${unit.format(r.start, 0)} to ${unit.format(r.endInclusive, 0)}") }
                DetailRow("NUC shutter", if (d.capabilities.manualShutter) "Supported" + (d.autoNucIntervalSeconds?.let { " · camera auto-NUC about every $it s" } ?: "") else "Not available")
                DetailGroup("Optional hardware features")
                d.capabilities.summary.forEach { (name, on) -> DetailRow(name, if (on) "Supported" else "Not available") }
                if (d.extras.isNotEmpty()) {
                    DetailGroup("Reported by camera")
                    d.extras.forEach { (k, v) -> DetailRow(k, v) }
                }
            }
        },
        confirmButton = { TextButton(onClose, shape = RoundedCornerShape(2.dp)) { Text("Close") } },
    )
}

@Composable
private fun DetailGroup(title: String) =
    Text(title, Modifier.padding(top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.4f), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f), fontSize = 13.sp)
    }
}
