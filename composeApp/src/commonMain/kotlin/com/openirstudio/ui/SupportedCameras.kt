package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.core.TempUnit
import com.openirstudio.device.CameraConnectionState
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.diag.hex4

private fun CameraDeviceProfile.rangeLabel(unit: TempUnit): String {
    val lo = gainModes.minOf { rangeCelsius(it).start }; val hi = gainModes.maxOf { rangeCelsius(it).endInclusive }
    return "${unit.format(lo, 0)} to ${unit.format(hi, 0)}" + if (gainModes.size > 1) " (${gainModes.joinToString("/") { it.label.removeSuffix(" Gain") }} gain)" else ""
}

/** Settings → Supported Cameras, level 1: every manufacturer registered in [CameraDriverRegistry.Default]. */
@Composable
fun SupportedCamerasScreen(state: StudioState, hud: HudController) {
    val registry = CameraDriverRegistry.Default
    SubPage(state, hud, "Supported Cameras", { state.screen = Screen.SETTINGS }) {
        registry.manufacturers.forEach { maker ->
            val n = registry.modelsOf(maker).size
            NavCard(maker, "$n ${if (n == 1) "model" else "models"}") { state.supportedManufacturer = maker; state.screen = Screen.SUPPORTED_MODELS }
        }
        Text("OpenIR reads each sensor's raw temperature data over USB, so a camera needs its own small driver module. Ordinary webcams and video-only (UVC) cameras carry no temperature data and can't be used as thermal cameras. Until a camera is attached the app shows simulated heat in Demo Mode.",
            Modifier.padding(top = 12.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Level 2: the models of [StudioState.supportedManufacturer], with native specs and a live "Connected" badge. */
@Composable
fun SupportedModelsScreen(state: StudioState, hud: HudController) {
    val maker = state.supportedManufacturer
    val models = maker?.let { CameraDriverRegistry.Default.modelsOf(it) }.orEmpty()
    val details by state.camera.cameraDetails.collectAsState()
    val unit = state.settings.unit
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SubPage(state, hud, maker ?: "Supported Cameras", { state.screen = Screen.SUPPORTED_CAMERAS }) {
        models.forEach { p ->
            val active = details?.let { it.vendorId == p.vendorId && it.productId == p.productId }
            val streaming = active == true && details?.connectionState == CameraConnectionState.STREAMING
            Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (active == true) Text(
                            if (streaming) "Connected" else "Detected", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.background(if (streaming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Text("Resolution: ${p.width}×${p.height}", Modifier.padding(top = 4.dp), fontSize = 13.sp)
                    Text("Refresh rate: ${p.nativeFps} Hz", fontSize = 13.sp)
                    Text("Temperature range: ${p.rangeLabel(unit)}", fontSize = 13.sp)
                    Text("USB ID: ${hex4(p.vendorId)}:${hex4(p.productId)}", fontSize = 13.sp, color = muted)
                }
            }
        }
    }
}
