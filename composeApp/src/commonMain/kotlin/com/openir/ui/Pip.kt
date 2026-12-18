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
    private var starting = false

    val available get() = state.services.visibleCamera != null

    fun refresh() {
        val svc = state.services.visibleCamera ?: return
        state.scope.launch { cameras = runCatching { svc.listCameras() }.getOrDefault(emptyList()); if (cameras.isEmpty()) message = "No camera found" }
    }

    /**
     * Brings the stream in line with what the user wants: running only while Picture-in-Picture is enabled in Settings, shown on the HUD, and the app is in front.
     * Called on every relevant change, so it is cheap and idempotent. Going to the background releases the camera; coming back reopens it.
     */
    fun sync(foreground: Boolean) {
        val s = state.settings
        val wanted = available && foreground && s.pipEnabled && s.pipShown
        if (wanted) { if (!active && !starting) start() } else if (active || starting) stop()
    }

    fun start() {
        val svc = state.services.visibleCamera ?: return
        val gen = ++generation
        starting = true
        state.scope.launch {
            stopStream()
            message = null
            val s = state.settings
            val st = runCatching { svc.open(s.pipCamera) { w, h, argb -> if (gen == generation) publish(w, h, argb) } }.getOrNull()
            if (gen == generation) starting = false
            if (st == null) { if (gen == generation) { message = "Camera unavailable or permission denied. Check that OpenIR may use the camera, then turn Picture-in-Picture on again."; s.pipEnabled = false } }
            else if (gen != generation) st() else { stopper = st; active = true }
        }
    }

    fun stop() { generation++; starting = false; stopStream() }

    private fun stopStream() { stopper?.invoke(); stopper = null; active = false; image = null }

    private fun publish(w: Int, h: Int, argb: IntArray) {
        image = argbToImageBitmap(w, h, argb)
    }
}

/** Draws the visible-light image filling the Picture-in-Picture box [target] (from [com.openir.core.PipLayout]). */
fun DrawScope.drawVisible(img: ImageBitmap, mirror: Boolean, target: Rect) {
    clipRect(target.left, target.top, target.right, target.bottom) {
        scale(if (mirror) -1f else 1f, 1f, pivot = target.center) {
            // Fill the fixed-size box with the middle of the image (never stretched), so every lens shows at the same window size.
            val src = com.openir.core.PipLayout.fillSource(img.width.toFloat(), img.height.toFloat(), target.width, target.height)
            drawImage(img, srcOffset = IntOffset(src.left.toInt(), src.top.toInt()), srcSize = IntSize(src.width.toInt().coerceAtLeast(1), src.height.toInt().coerceAtLeast(1)),
                dstOffset = IntOffset(target.left.toInt(), target.top.toInt()), dstSize = IntSize(target.width.toInt().coerceAtLeast(1), target.height.toInt().coerceAtLeast(1)), filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium)
        }
    }
    drawRect(Color.White.copy(alpha = 0.8f), target.topLeft, target.size, style = Stroke(1.5f * density))
}

/** Picture-in-Picture camera controls, shown inside Settings → HUD & Overlays so nothing floats over the live view. */
@Composable
fun PipSettings(state: OpenIrState) {
    val s = state.settings
    val cam = state.visible
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { cam.refresh() }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show the rear camera", Modifier.weight(1f), fontSize = 15.sp)
            Switch(s.pipEnabled, { s.pipEnabled = it; if (it) s.pipShown = true })
        }
        cam.message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
        Box2 {
            OutlinedButton({ cam.refresh(); menu = true }, shape = RoundedCornerShape(2.dp)) { Text(cam.cameras.getOrNull(s.pipCamera) ?: "Camera 1") }
            DropdownMenu(menu, { menu = false }) {
                if (cam.cameras.isEmpty()) DropdownMenuItem({ Text("No camera found") }, { menu = false })
                cam.cameras.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { s.pipCamera = i; menu = false; if (cam.active) cam.start() }) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Mirror", Modifier.weight(1f), fontSize = 14.sp); Switch(s.pipMirror, { s.pipMirror = it }) }
    }
}


@Composable
private fun Box2(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box { content() }
