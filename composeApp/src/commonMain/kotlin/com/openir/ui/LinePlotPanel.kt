package com.openir.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.LinePlotDock
import com.openir.core.LineProfile

/** Reused across frames so a 25 Hz redraw allocates no path. */
private class LinePlotScratch { val path = Path() }

/**
 * Docked 2D plot of the line profile (temperature vs distance in native pixels or %). Composed by [Hud], so it fades with the idle
 * auto-hide and disappears in Clean View / diagnostic capture; it is never part of saved media. Press / drag scrubs the shared cursor
 * (drawn on the image too); tapping the readout line switches the x axis between px and %.
 */
@Composable
fun LinePlotPanel(state: OpenIrState, hud: HudController, plan: LinePlotDock.Plan, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scratch = remember { LinePlotScratch() }
    val ink = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
    HudPill(hud, modifier.size(plan.widthDp.dp, plan.heightDp.dp)) {
        Canvas(
            Modifier.fillMaxSize().padding(6.dp)
                .semantics { contentDescription = "Line profile plot. Drag to move the cursor along the line; tap the top line to switch between pixels and percent." }
                .pointerInput("hover") {
                    // Desktop mouse hover over the plot (below the header) moves the shared cursor without a button press.
                    val headerPx = 16.dp.toPx()
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent()
                            if (ev.type != PointerEventType.Move) continue
                            val c = ev.changes[0]
                            if (c.type != PointerType.Mouse || c.pressed || c.position.y <= headerPx) continue
                            state.hoverLineCursor((c.position.x / size.width.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val headerPx = 16.dp.toPx()
                        if (down.position.y <= headerPx) { // header tap toggles the x axis units
                            state.lineAxisPercent = !state.lineAxisPercent
                            return@awaitEachGesture
                        }
                        fun set(x: Float) { state.lineCursor = (x / size.width.toFloat()).coerceIn(0f, 1f) }
                        set(down.position.x); down.consume()
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            set(c.position.x); c.consume()
                        }
                    }
                },
        ) { drawLinePlot(state, scratch, measurer, ink, density.density) }
    }
}

private fun DrawScope.drawLinePlot(state: OpenIrState, scratch: LinePlotScratch, measurer: TextMeasurer, ink: Color, dp: Float) {
    val prof: LineProfile = state.lineProfile() ?: return // reading frame / line state here redraws the canvas without recomposing
    val s = state.settings
    val unit = s.unit; val d = s.decimals
    val small = TextStyle(fontSize = 9.sp, color = ink)
    val headStyle = TextStyle(fontSize = 10.sp, color = ink)
    var headLayout = measurer.measure("Min ${prof.minText(unit, d)}  Avg ${prof.avgText(unit, d)}  Max ${prof.maxText(unit, d)}  ΔT ${prof.deltaText(unit, d)}", headStyle, maxLines = 1, softWrap = false)
    // Narrow panel: drop the words, keep the four values in the same order.
    if (headLayout.size.width > size.width) headLayout = measurer.measure("${prof.minText(unit, d)} · ${prof.avgText(unit, d)} · ${prof.maxText(unit, d)} · Δ${prof.deltaText(unit, d)}", headStyle, maxLines = 1, softWrap = false)
    drawText(headLayout, topLeft = Offset.Zero)

    val top = 15f * dp; val bottom = 13f * dp
    val plotW = size.width; val plotH = (size.height - top - bottom).coerceAtLeast(8f)
    drawRect(Color(0xFF50555C).copy(alpha = 0.9f), Offset(0f, top), Size(plotW, plotH))
    if (prof.count < 1) return

    // Y range: the line's own min / max; a flat line gets a small band so it draws mid-plot instead of dividing by zero.
    val span = (prof.maxC - prof.minC).let { if (it < 0.05) 1.0 else it }
    val lo = if (prof.maxC - prof.minC < 0.05) prof.minC - 0.5 else prof.minC
    fun px(i: Int) = if (prof.count <= 1) plotW / 2f else i.toFloat() / (prof.count - 1) * plotW
    fun py(c: Double) = top + plotH - ((c - lo) / span).toFloat() * plotH
    val path = scratch.path
    path.rewind()
    for (i in 0 until prof.count) { val x = px(i); val y = py(prof.celsius[i]); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    drawPath(path, Color.Black, style = Stroke(3.5f * dp))
    drawPath(path, LineColor, style = Stroke(2f * dp))
    drawCircle(Color(0xFFFF5252), 3f * dp, Offset(px(prof.maxIndex), py(prof.maxC)))
    drawCircle(Color(0xFF40C4FF), 3f * dp, Offset(px(prof.minIndex), py(prof.minC)))

    // Cursor: vertical rule + value readout; the matching dot is drawn on the image by drawLineProbe.
    val cur = state.lineCursor
    val axis = if (state.lineAxisPercent) "%" else "px"
    val endLabel = if (state.lineAxisPercent) "100%" else "${prof.lengthPx.toInt()} px"
    if (cur != null) {
        val i = prof.indexAt(cur); val x = px(i)
        drawLine(Color.White, Offset(x, top), Offset(x, top + plotH), 1.5f * dp)
        val at = if (state.lineAxisPercent) "${prof.percent(i).toInt()}%" else "${prof.distancePx(i).toInt()} px"
        val t = measurer.measure("$at · ${unit.format(prof.celsius[i], d)}", TextStyle(fontSize = 9.sp, color = ink), maxLines = 1, softWrap = false)
        drawText(t, topLeft = Offset((x - t.size.width / 2f).coerceIn(0f, (plotW - t.size.width).coerceAtLeast(0f)), top + plotH + 1f * dp))
    } else {
        drawText(measurer.measure("0 $axis", small, maxLines = 1, softWrap = false), topLeft = Offset(0f, top + plotH + 1f * dp))
        val e = measurer.measure(endLabel, small, maxLines = 1, softWrap = false)
        drawText(e, topLeft = Offset((plotW - e.size.width).coerceAtLeast(0f), top + plotH + 1f * dp))
    }
}
