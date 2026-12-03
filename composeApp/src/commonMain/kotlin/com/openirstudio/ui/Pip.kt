package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import com.openirstudio.core.sobelEdges
import com.openirstudio.platform.argbToImageBitmap
import com.openirstudio.settings.PipMode
import kotlinx.coroutines.launch

/** Owns the visible-light camera stream shown behind / beside the thermal image. */
class VisibleCameraController(private val state: StudioState) {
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
        val src = if (state.settings.pipEdges) sobelEdges(argb, w, h) else argb
        image = argbToImageBitmap(w, h, src)
    }
}

/** Draws the visible-light image either as a PiP window or alpha-blended over the thermal image, with alignment offsets. */
fun DrawScope.drawVisible(img: ImageBitmap, dst: Rect, s: com.openirstudio.settings.AppSettings) {
    val window = s.pipMode == PipMode.WINDOW
    val target = if (window) {
        val w = (dst.width * s.pipWindowSize.toFloat()).coerceAtLeast(40f)
        Rect(Offset(dst.left + 8f * density, dst.bottom - w * 0.75f - 8f * density), Size(w, w * 0.75f))
    } else dst
    val aspect = img.height.toFloat() / img.width
    val iw = target.width * s.pipScale.toFloat()
    val ih = iw * aspect
    val cx = target.center.x + s.pipOffsetX.toFloat() * target.width
    val cy = target.center.y + s.pipOffsetY.toFloat() * target.height
    val alpha = if (window) 1f else s.pipAlpha.toFloat()
    clipRect(target.left, target.top, target.right, target.bottom) {
        scale(if (s.pipMirror) -1f else 1f, 1f, pivot = Offset(cx, cy)) {
            drawImage(img, dstOffset = IntOffset((cx - iw / 2).toInt(), (cy - ih / 2).toInt()), dstSize = IntSize(iw.toInt().coerceAtLeast(1), ih.toInt().coerceAtLeast(1)), alpha = alpha)
        }
    }
    if (window) drawRect(Color.White.copy(alpha = 0.8f), target.topLeft, target.size, style = Stroke(1.5f * density))
}

@Composable
private fun LabeledSlider(label: String, value: Double, range: ClosedFloatingPointRange<Float>, format: (Double) -> String, onChange: (Double) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label, fontSize = 13.sp); Text(format(value), fontSize = 13.sp) }
        Slider(value.toFloat().coerceIn(range), { onChange(it.toDouble()) }, valueRange = range)
    }
}

/** Floating alignment panel for the visible-light overlay. Keeps the live view visible while adjusting. */
@Composable
fun PipPanel(state: StudioState, hud: HudController, modifier: Modifier = Modifier) {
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
                Text("Camera overlay", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton({ state.pipPanelOpen = false }, shape = RoundedCornerShape(2.dp)) { Text("Close") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Show visible-light camera", Modifier.weight(1f), fontSize = 15.sp)
                Switch(s.pipEnabled, { s.pipEnabled = it; if (it) cam.start() else cam.stop() })
            }
            cam.message?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            Box2 {
                OutlinedButton({ cam.refresh(); menu = true }, shape = RoundedCornerShape(2.dp)) { Text(cam.cameras.getOrNull(s.pipCamera) ?: "Camera ${s.pipCamera + 1}") }
                DropdownMenu(menu, { menu = false }) {
                    if (cam.cameras.isEmpty()) DropdownMenuItem({ Text("No camera found") }, { menu = false })
                    cam.cameras.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { s.pipCamera = i; menu = false; if (s.pipEnabled) cam.start() }) }
                }
            }
            ChoiceRowCompact(PipMode.entries, s.pipMode, { it.label }) { s.pipMode = it }
            if (s.pipMode == PipMode.OVERLAY) LabeledSlider("Opacity", s.pipAlpha, 0.05f..1f, { "${(it * 100).toInt()} %" }) { s.pipAlpha = it }
            else LabeledSlider("Window size", s.pipWindowSize, 0.15f..0.7f, { "${(it * 100).toInt()} %" }) { s.pipWindowSize = it }
            LabeledSlider("Offset X", s.pipOffsetX, -0.5f..0.5f, { fmt2(it) }) { s.pipOffsetX = it }
            LabeledSlider("Offset Y", s.pipOffsetY, -0.5f..0.5f, { fmt2(it) }) { s.pipOffsetY = it }
            LabeledSlider("Scale", s.pipScale, 0.5f..2.5f, { fmt2(it) + "×" }) { s.pipScale = it }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Mirror", Modifier.weight(1f), fontSize = 14.sp); Switch(s.pipMirror, { s.pipMirror = it }) }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Edges only (outline overlay)", Modifier.weight(1f), fontSize = 14.sp); Switch(s.pipEdges, { s.pipEdges = it }) }
            TextButton({ s.pipOffsetX = 0.0; s.pipOffsetY = 0.0; s.pipScale = 1.0 }, shape = RoundedCornerShape(2.dp)) { Text("Reset alignment") }
        }
    }
}

private fun fmt2(v: Double) = com.openirstudio.core.formatFixed(v, 2)

@Composable
private fun Box2(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box { content() }

@Composable
private fun <T> ChoiceRowCompact(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { o ->
            val sel = o == selected
            androidx.compose.foundation.layout.Box(
                Modifier.weight(1f).heightIn(min = 40.dp).background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp)).clickable { onSelect(o) },
                contentAlignment = Alignment.Center,
            ) { Text(label(o), fontSize = 13.sp, color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
