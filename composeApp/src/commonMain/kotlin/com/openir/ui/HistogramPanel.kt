package com.openir.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.HistogramBuffer
import com.openir.core.HistogramColors
import com.openir.core.HistogramConfig
import com.openir.core.HistogramDock
import com.openir.core.HistogramMarkerKind
import com.openir.core.HistogramMarkers
import com.openir.core.HistogramScale
import com.openir.core.HistogramTick
import com.openir.core.HistogramTicks
import com.openir.core.TempUnit

/** Per-panel scratch kept across frames: bar colours (reused array) and the tick labels, rebuilt only when their inputs change. */
private class HistogramScratch {
    val colors = IntArray(HistogramConfig.MAX_BINS)
    var ticks: List<HistogramTick> = emptyList()
    private var tCamera: String? = null; private var tGain: Any? = null; private var tLo = 0; private var tHi = 0
    private var tBins = 0; private var tCount = 0; private var tUnit: TempUnit? = null; private var tDecimals = -1; private var tRad: Any? = null

    fun ticksFor(state: OpenIrState, buf: HistogramBuffer, count: Int): List<HistogramTick> {
        val f = state.frame ?: return emptyList()
        val s = state.settings; val rad = state.radiometryKey()
        if (tCamera == buf.cameraId && tGain == buf.gain && tLo == buf.lo && tHi == buf.hi && tBins == buf.bins && tCount == count &&
            tUnit == s.unit && tDecimals == s.decimals && tRad == rad) return ticks
        ticks = HistogramTicks.compute(buf, count, f.profile, buf.gain, state::celsius, s.unit, s.decimals)
        tCamera = buf.cameraId; tGain = buf.gain; tLo = buf.lo; tHi = buf.hi; tBins = buf.bins; tCount = count
        tUnit = s.unit; tDecimals = s.decimals; tRad = rad
        return ticks
    }
}

/**
 * Compact live histogram of the raw sensor values, docked by [HistogramDock] inside the HUD. It is composed by [Hud], so it fades with
 * the idle auto-hide and disappears in Clean View / diagnostic capture; while it is off screen it tells the engine to stop binning.
 * Bars use the active palette (inversion included); tap switches linear / logarithmic.
 */
@Composable
fun HistogramPanel(state: OpenIrState, hud: HudController, plan: HistogramDock.Plan, modifier: Modifier = Modifier) {
    val s = state.settings
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scratch = remember { HistogramScratch() }
    val bins = HistogramConfig.binsFor(plan.widthDp - 12f)
    DisposableEffect(state) { state.histogram.active = true; onDispose { state.histogram.active = false } }
    LaunchedEffect(bins) { state.histogram.bins = bins }
    val onSurface = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
    HudPill(hud, modifier.size(plan.widthDp.dp, plan.heightDp.dp)) {
        Canvas(
            Modifier.fillMaxSize().padding(6.dp)
                .semantics { contentDescription = "Live histogram of raw values. Tap to switch between linear and logarithmic counts." }
                .clickable { s.histogramLog = !s.histogramLog },
        ) {
            state.histogramVersion // new result published: redraw (no recomposition)
            drawHistogram(state, scratch, measurer, onSurface, density.density)
        }
    }
}

private fun DrawScope.drawHistogram(state: OpenIrState, scratch: HistogramScratch, measurer: TextMeasurer, ink: Color, dp: Float) {
    val f = state.frame ?: return
    val buf = state.histogram.result
    if (buf.isEmpty || buf.cameraId != f.profile.id) return // nothing yet, or a result from the previous camera
    val s = state.settings
    val lut = s.palette.table(s.invertPalette)
    val labelStyle = TextStyle(fontSize = 9.sp, color = ink)
    val labelH = 13f * dp
    val plotW = size.width; val plotH = (size.height - labelH).coerceAtLeast(8f)

    // Plot backdrop: mid grey so both the black and the white end of any palette stay visible.
    drawRect(Color(0xFF50555C).copy(alpha = 0.9f), Offset.Zero, Size(plotW, plotH))

    // Bars, coloured exactly as those raw values appear in the image.
    HistogramColors.fill(buf, state.spanLo, state.spanHi, lut, scratch.colors)
    val bw = plotW / buf.bins; val minBar = 1.5f * dp
    for (i in 0 until buf.bins) {
        val c = buf.counts[i]
        if (c == 0) continue
        val h = (HistogramScale.fraction(c, buf.peak, s.histogramLog) * plotH).coerceAtLeast(minBar)
        drawRect(Color(scratch.colors[i]), Offset(i * bw, plotH - h), Size(bw + 0.4f, h))
    }

    // Markers: span ends carry the palette's end colours, alarms are dashed in those colours, the isotherm uses its own paint colour.
    val dash = PathEffect.dashPathEffect(floatArrayOf(5f * dp, 3f * dp))
    for (m in HistogramMarkers.compute(buf, state.histogramCuts())) {
        val x = m.fraction * plotW
        val (color, dashed, width) = when (m.kind) {
            HistogramMarkerKind.SPAN_LO -> Triple(lut[0], false, 1.5f)
            HistogramMarkerKind.SPAN_HI -> Triple(lut[255], false, 1.5f)
            HistogramMarkerKind.ISOTHERM -> Triple(s.isothermColor.argb, false, 2f)
            HistogramMarkerKind.ALARM_LOW -> Triple(lut[0], true, 1.5f)
            HistogramMarkerKind.ALARM_HIGH -> Triple(lut[255], true, 1.5f)
        }
        val halo = Color(HistogramColors.contrast(color)).copy(alpha = 0.85f)
        val alpha = if (m.offScale != 0) 0.5f else 1f
        drawLine(halo.copy(alpha = halo.alpha * alpha), Offset(x, 0f), Offset(x, plotH), (width + 2f) * dp, pathEffect = if (dashed) dash else null)
        drawLine(Color(color).copy(alpha = alpha), Offset(x, 0f), Offset(x, plotH), width * dp, pathEffect = if (dashed) dash else null)
        // Cap: a small triangle so a marker is findable on a crowded plot (points inward when the real position is off-plot).
        val t = 5f * dp
        val cap = Path().apply {
            when (m.offScale) {
                -1 -> { moveTo(x + t, 0f); lineTo(x, t / 2); lineTo(x + t, t) }
                1 -> { moveTo(x - t, 0f); lineTo(x, t / 2); lineTo(x - t, t) }
                else -> { moveTo(x - t / 2, 0f); lineTo(x + t / 2, 0f); lineTo(x, t) }
            }
            close()
        }
        drawPath(cap, halo); drawPath(cap, Color(color))
    }

    // Tick labels at bin edges in the active unit; the last one carries the unit symbol.
    val count = if (plotW >= 200f * dp) 5 else 4
    for (t in scratch.ticksFor(state, buf, count)) {
        val layout = measurer.measure(t.label, labelStyle, maxLines = 1, softWrap = false)
        val x = (t.fraction * plotW - layout.size.width / 2f).coerceIn(0f, (plotW - layout.size.width).coerceAtLeast(0f))
        drawText(layout, topLeft = Offset(x, plotH + 1f * dp))
    }
    if (s.histogramLog) drawText(measurer.measure("LOG", TextStyle(fontSize = 8.sp, color = ink)), topLeft = Offset(3f * dp, 2f * dp))
}
