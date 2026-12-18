package com.openir.ui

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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.platform.argbToImageBitmap
import kotlinx.coroutines.launch

/** Owns the visible-light camera stream shown behind / beside the thermal image. */
class VisibleCameraController(private val state: OpenIrState) {
    var cameras by mutableStateOf<List<String>>(emptyList()); private set
    var image by mutableStateOf<ImageBitmap?>(null); private set
    var active by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    private var stopper: (() -> Unit)? = null
    private var generation = 0

    val available get() = state.services.visibleCamera != null

    fun refresh() {
        val svc = state.services.visibleCamera ?: return
        state.scope.launch { cameras = runCatching { svc.listCameras() }.getOrDefault(emptyList()); if (cameras.isEmpty()) message = "No camera found" }
    }

    fun start() {
        val svc = state.services.visibleCamera ?: return
        val gen = ++generation
        state.scope.launch {
            stopStream()
            message = null
            val s = state.settings
            val st = runCatching { svc.open(s.pipCamera) { w, h, argb -> if (gen == generation) publish(w, h, argb) } }.getOrNull()
            if (st == null) { message = "Camera unavailable or permission denied"; s.pipEnabled = false }
            else if (gen != generation) st() else { stopper = st; active = true }
        }
    }

    fun stop() { generation++; stopStream() }

    private fun stopStream() { stopper?.invoke(); stopper = null; active = false; image = null }

    private fun publish(w: Int, h: Int, argb: IntArray) {
        image = argbToImageBitmap(w, h, argb)
    }
}

/** Draws the visible-light image filling the Picture-in-Picture box [target] (from [com.openir.core.PipLayout]); the box already has the image's aspect ratio. */
fun DrawScope.drawVisible(img: ImageBitmap, mirror: Boolean, target: Rect) {
    clipRect(target.left, target.top, target.right, target.bottom) {
        scale(if (mirror) -1f else 1f, 1f, pivot = target.center) {
            drawImage(img, dstOffset = IntOffset(target.left.toInt(), target.top.toInt()), dstSize = IntSize(target.width.toInt().coerceAtLeast(1), target.height.toInt().coerceAtLeast(1)))
        }
    }
    drawRect(Color.White.copy(alpha = 0.8f), target.topLeft, target.size, style = Stroke(1.5f * density))
}

/** Floating panel for the Picture-in-Picture camera. Keeps the live view visible while adjusting. */
@Composable
fun PipPanel(state: OpenIrState, hud: HudController, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val s = state.settings
    val cam = state.visible
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { cam.refresh() }
    androidx.compose.material3.Surface(
        modifier.widthIn(max = 460.dp).fillMaxWidth(), shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), shadowElevation = 8.dp,
    ) {
        Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Picture-in-Picture Camera", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton({ state.pipPanelOpen = false }, shape = RoundedCornerShape(2.dp)) { Text("Close") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Show the rear camera", Modifier.weight(1f), fontSize = 15.sp)
                Switch(s.pipEnabled, { s.pipEnabled = it; if (it) cam.start() else cam.stop() })
            }
            cam.message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            Box2 {
                OutlinedButton({ cam.refresh(); menu = true }, shape = RoundedCornerShape(2.dp)) { Text(cam.cameras.getOrNull(s.pipCamera) ?: "Camera 1") }
                DropdownMenu(menu, { menu = false }) {
                    if (cam.cameras.isEmpty()) DropdownMenuItem({ Text("No camera found") }, { menu = false })
                    cam.cameras.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { s.pipCamera = i; menu = false; if (s.pipEnabled) cam.start() }) }
                }
            }
            Text("The window has a fixed size that fits your screen, sits in the lower-left corner, and stays clear of the controls.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Mirror", Modifier.weight(1f), fontSize = 14.sp); Switch(s.pipMirror, { s.pipMirror = it }) }
        }
    }
}


@Composable
private fun Box2(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box { content() }
