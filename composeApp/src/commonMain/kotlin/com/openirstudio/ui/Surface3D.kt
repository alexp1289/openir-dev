package com.openirstudio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Screen-space projection of the elevation surface. Pure math so it can be unit tested. */
class SurfaceCamera(val yaw: Float, val pitch: Float) {
    private val cy = cos(yaw); private val sy = sin(yaw); private val cp = cos(pitch); private val sp = sin(pitch)
    /** Returns screen x, screen y (up is negative) and a depth key (larger = nearer the viewer). */
    fun project(x: Float, y: Float, z: Float, out: FloatArray) {
        val rx = x * cy - y * sy
        val ry = x * sy + y * cy
        out[0] = rx
        out[1] = -(z * cp + ry * sp)
        out[2] = -ry * cp + z * sp
    }
}

/**
 * Interactive 3D thermal elevation surface (software painter's-algorithm mesh). Heights come from the native
 * sensor matrix (block-averaged); colours use the active palette. Drag = orbit, pinch / wheel = zoom, double-tap = reset.
 */
@Composable
fun Surface3DView(state: StudioState, modifier: Modifier = Modifier) {
    var yaw by remember { mutableStateOf(-0.55f) }
    var pitch by remember { mutableStateOf(0.85f) }
    var zoom by remember { mutableStateOf(1f) }
    val measurer = rememberTextMeasurer()
    Canvas(
        modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, z, _ ->
                    yaw += pan.x * 0.008f
                    pitch = (pitch + pan.y * 0.008f).coerceIn(0.1f, 1.5f)
                    zoom = (zoom * z).coerceIn(0.4f, 4f)
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { yaw = -0.55f; pitch = 0.85f; zoom = 1f }) }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Scroll) zoom = (zoom * (1f - e.changes.first().scrollDelta.y * 0.08f)).coerceIn(0.4f, 4f)
                    }
                }
            },
    ) {
        drawRect(Color.Black)
        val a = state.analysis ?: return@Canvas
        val f = a.frame
        val w = f.profile.width; val h = f.profile.height
        val step = max(1, w / 64)
        val gx = w / step; val gy = h / step
        val lo = state.spanLo; val hi = max(state.spanHi, state.spanLo + 1)
        val lut = state.settings.palette.table(state.settings.invertPalette)
        val t = FloatArray(gx * gy)
        for (j in 0 until gy) for (i in 0 until gx) {
            var sum = 0L
            for (dy in 0 until step) for (dx in 0 until step) sum += f.raw[(j * step + dy) * w + i * step + dx]
            t[j * gx + i] = (((sum / (step * step)).toInt() - lo).toFloat() / (hi - lo)).coerceIn(0f, 1f)
        }
        val cam = SurfaceCamera(yaw, pitch)
        val aspect = w.toFloat() / h
        val heightScale = 0.45f
        val sc = min(size.width / (aspect + 0.7f), size.height / 1.5f) * zoom
        val ox = size.width / 2f; val oy = size.height * 0.55f
        val p = FloatArray(3)
        val sx = FloatArray(gx * gy); val sy = FloatArray(gx * gy); val dp = FloatArray(gx * gy)
        for (j in 0 until gy) for (i in 0 until gx) {
            val k = j * gx + i
            cam.project((i / (gx - 1f) - 0.5f) * aspect, j / (gy - 1f) - 0.5f, t[k] * heightScale, p)
            sx[k] = ox + p[0] * sc; sy[k] = oy + p[1] * sc; dp[k] = p[2]
        }
        val quads = ArrayList<Int>((gx - 1) * (gy - 1))
        for (j in 0 until gy - 1) for (i in 0 until gx - 1) quads.add(j * gx + i)
        quads.sortBy { dp[it] + dp[it + 1] + dp[it + gx] + dp[it + gx + 1] } // far first
        val path = Path()
        for (q in quads) {
            val a0 = q; val a1 = q + 1; val a2 = q + gx + 1; val a3 = q + gx
            path.rewind()
            path.moveTo(sx[a0], sy[a0]); path.lineTo(sx[a1], sy[a1]); path.lineTo(sx[a2], sy[a2]); path.lineTo(sx[a3], sy[a3]); path.close()
            val tm = (t[a0] + t[a1] + t[a2] + t[a3]) / 4f
            val c = Color(lut[(tm * 255f).toInt().coerceIn(0, 255)])
            drawPath(path, c, style = Fill)
            drawPath(path, c, style = Stroke(0.8f)) // hides hairline seams between quads
        }
        val hint = measurer.measure("3D surface · drag to orbit · pinch / wheel to zoom · double-tap to reset", TextStyle(color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp))
        drawText(hint, topLeft = Offset(12f * density, size.height - hint.size.height - 150f * density))
    }
}
