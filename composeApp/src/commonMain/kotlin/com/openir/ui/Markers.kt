package com.openir.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.openir.core.FrameAnalysis
import com.openir.core.Marker
import com.openir.core.Palette
import com.openir.core.TempUnit

class MarkerStyle(
    val unit: TempUnit, val decimals: Int,
    val center: Boolean, val hot: Boolean, val cold: Boolean, val avg: Boolean,
    /** Pixels per "dp" so overlays scale with DPI on screen and with image size in snapshots. */
    val px: Float,
    /** Pixels at the right edge of the view occupied by the scale bar; labels never render behind it. */
    val rightReserve: Float = 0f,
)

/**
 * How many laid-out strings a [TextMeasurer] for overlays keeps. The default (8) is smaller than the label count with a few spots, a box,
 * a line, and the markers on screen, so every label was laid out again every frame; 64 holds a full set with room to spare.
 */
const val OVERLAY_TEXT_CACHE = 64

/** Reuse / rebuild counts for [overlayTextStyle] (diagnostics). The `TextMeasurer`'s own layout cache is not observable from here. */
internal val overlayTextStats = com.openir.core.LabelCacheStats()

private class StyleMemo(val size: TextUnit, val style: TextStyle)
@kotlin.concurrent.Volatile private var styleMemo: List<StyleMemo> = emptyList()

/**
 * White overlay text at [size]. The same few sizes recur every frame, so the [TextStyle] objects are remembered instead of rebuilt per
 * label per frame. Copy-on-write and tiny, so it is safe from any thread (the screen, snapshots, and the recording burn-in all draw).
 */
internal fun overlayTextStyle(size: TextUnit): TextStyle {
    val cur = styleMemo
    for (i in cur.indices) { val e = cur[i]; if (e.size == size) { overlayTextStats.noteReuse(); return e.style } }
    overlayTextStats.noteBuild()
    val s = TextStyle(color = Color.White, fontSize = size)
    styleMemo = if (cur.size >= 8) listOf(StyleMemo(size, s)) else cur + StyleMemo(size, s)
    return s
}

private val HotColor = Color(0xFFFF5A36)
private val ColdColor = Color(0xFF4FC3FF)
private val SpotColor = Color(0xFF7CFF8A)

/** Draws spot / min / max markers on a thermal image placed at [dst]. Positions come from the native matrix. */
fun DrawScope.drawMarkers(a: FrameAnalysis, dst: Rect, style: MarkerStyle, celsius: (Int) -> Double, measurer: TextMeasurer) {
    val labelRight = minOf(dst.right, size.width - style.rightReserve)
    val w = a.frame.profile.width.toFloat(); val h = a.frame.profile.height.toFloat()
    val sx = dst.width / w; val sy = dst.height / h
    fun pos(m: Marker) = Offset(dst.left + (m.x + 0.5f) * sx, dst.top + (m.y + 0.5f) * sy)
    val fontPx = 13f * style.px
    val fs: TextUnit = (fontPx / density * 1f).let { (it * fontScale).sp }

    fun label(m: Marker, p: Offset, text: String, color: Color) {
        val r = 5f * style.px
        drawCircle(Color.Black.copy(alpha = 0.6f), r + 1.5f * style.px, p)
        drawCircle(color, r, p, style = Stroke(2f * style.px))
        val layout = measurer.measure(text, overlayTextStyle(fs))
        val padX = 5f * style.px; val padY = 2f * style.px
        val bw = layout.size.width + 2 * padX; val bh = layout.size.height + 2 * padY
        var bx = p.x + r + 4f * style.px
        if (bx + bw > labelRight) bx = p.x - r - 4f * style.px - bw
        val by = (p.y - bh / 2).coerceIn(dst.top, (dst.bottom - bh).coerceAtLeast(dst.top))
        drawRoundRect(Color.Black.copy(alpha = 0.55f), Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px))
        drawText(layout, topLeft = Offset(bx + padX, by + padY))
    }
    fun t(m: Marker) = style.unit.format(celsius(m.raw), style.decimals)

    if (style.center) {
        val p = pos(a.center); val arm = 9f * style.px
        for (c in listOf(Color.Black to 4f, Color.White to 2f)) {
            drawLine(c.first, Offset(p.x - arm, p.y), Offset(p.x + arm, p.y), c.second * style.px)
            drawLine(c.first, Offset(p.x, p.y - arm), Offset(p.x, p.y + arm), c.second * style.px)
        }
        val layout = measurer.measure(t(a.center), overlayTextStyle(fs))
        val bx = (p.x - layout.size.width / 2f).coerceIn(dst.left, (dst.right - layout.size.width).coerceAtLeast(dst.left))
        val by = (p.y + arm + 3f * style.px).coerceAtMost(dst.bottom - layout.size.height)
        drawRoundRect(Color.Black.copy(alpha = 0.55f), Offset(bx - 4f * style.px, by - 1f), Size(layout.size.width + 8f * style.px, layout.size.height + 2f), CornerRadius(6f * style.px))
        drawText(layout, topLeft = Offset(bx, by))
    }
    if (style.hot) label(a.max, pos(a.max), "▲ " + t(a.max), HotColor)
    if (style.cold) label(a.min, pos(a.min), "▼ " + t(a.min), ColdColor)
    a.user?.let { label(it, pos(it), "S1 " + t(it), SpotColor) }
}

/** Vertical gradient scale bar with min/max labels. */
fun DrawScope.drawScaleBar(rect: Rect, palette: Palette, inverted: Boolean, topText: String, bottomText: String, style: MarkerStyle, measurer: TextMeasurer) {
    val steps = 64
    val stepH = rect.height / steps
    for (i in 0 until steps) {
        val t = 1.0 - i / (steps - 1.0)
        drawRect(Color(palette.colorAt(t, inverted)), Offset(rect.left, rect.top + i * stepH), Size(rect.width, stepH + 1f))
    }
    drawRect(Color.White.copy(alpha = 0.7f), rect.topLeft, rect.size, style = Stroke(1f * style.px))
    val fs = (13f * style.px / density * fontScale).sp
    for ((text, top) in listOf(topText to true, bottomText to false)) {
        val l = measurer.measure(text, overlayTextStyle(fs))
        val x = (rect.left - l.size.width - 6f * style.px).coerceAtLeast(0f)
        val y = if (top) rect.top else rect.bottom - l.size.height
        drawRoundRect(Color.Black.copy(alpha = 0.55f), Offset(x - 3f * style.px, y - 1f), Size(l.size.width + 6f * style.px, l.size.height + 2f), CornerRadius(5f * style.px))
        drawText(l, topLeft = Offset(x, y))
    }
}

private val CustomColor = Color(0xFF00E5FF)
/** Second spot S2 (magenta so it never reads as S1). */
val Spot2Color = Color(0xFFFF4DFF)

/** Draws the single custom spot (cyan target + live temperature pill) at normalised [spot] inside [dst]. */
fun DrawScope.drawCustomSpot(
    a: FrameAnalysis, spot: Offset, dst: Rect, style: MarkerStyle, celsius: (Int) -> Double, emissivity: Double, measurer: TextMeasurer,
    /** Label prefix ("S1" / "S2") and colour; [suffix] is appended to the temperature (e.g. the dT readout). */
    tag: String? = null, color: Color = CustomColor, suffix: String? = null,
    /** When set, the pill dodges the pills this placer already holds (call [com.openir.core.SpotLabelPlacer.reset] once per frame). */
    placer: com.openir.core.SpotLabelPlacer? = null,
): Rect? {
    val w = a.frame.profile.width; val h = a.frame.profile.height
    val x = (spot.x * w).toInt().coerceIn(0, w - 1); val y = (spot.y * h).toInt().coerceIn(0, h - 1)
    val p = Offset(dst.left + spot.x.coerceIn(0f, 1f) * dst.width, dst.top + spot.y.coerceIn(0f, 1f) * dst.height)
    val r = 8f * style.px; val gap = 3f * style.px; val arm = 5f * style.px
    for ((c, wd) in listOf(Color.Black to 4f, color to 2f)) {
        drawCircle(c, r, p, style = Stroke(wd * style.px))
        for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f)))
            drawLine(c, p + d * (r + gap - arm), p + d * (r + gap + arm), wd * style.px)
    }
    val text = (if (tag != null) "$tag " else "") + style.unit.format(celsius(a.frame.raw[y * w + x]), style.decimals) + (if (suffix != null) " · $suffix" else "") +
        if (kotlin.math.abs(emissivity - com.openir.core.Environment.FACTORY_EMISSIVITY) < 0.005) "" else " · " + com.openir.core.SurfaceFinish.shortLabel(emissivity)
    val layout = measurer.measure(text, overlayTextStyle(((13f * style.px / density) * fontScale).sp))
    val padX = 5f * style.px; val padY = 2f * style.px
    val bw = layout.size.width + 2 * padX; val bh = layout.size.height + 2 * padY
    val labelRight = minOf(dst.right, size.width - style.rightReserve)
    val off = r + gap + arm + 3f * style.px
    val bx: Float; val by: Float
    if (placer != null) {
        placer.place(p.x, p.y, bw, bh, off, dst.left, dst.top, labelRight, dst.bottom)
        bx = placer.x; by = placer.y
    } else {
        val pos = com.openir.core.placeSpotLabel(p.x, p.y, bw, bh, off, dst.left, dst.top, labelRight, dst.bottom)
        bx = pos.x; by = pos.y
    }
    drawRoundRect(Color.Black.copy(alpha = 0.65f), Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px))
    drawRoundRect(color, Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px), style = Stroke(1f * style.px))
    drawText(layout, topLeft = Offset(bx + padX, by + padY))
    return Rect(Offset(bx, by), Size(bw, bh))
}

private val RoiColor = Color(0xFFFFD54F)

/** Draws the ROI rectangle with a Min / Max / Avg / ΔT readout, measured on the native matrix. */
fun DrawScope.drawRoi(
    a: FrameAnalysis, box: com.openir.core.RoiBox, dst: Rect, style: MarkerStyle, celsius: (Int) -> Double, measurer: TextMeasurer,
    /** Optional memo so unchanged pixel bounds on an unchanged frame skip the matrix scan. */
    cache: com.openir.core.RoiStatsCache? = null, radiometryKey: Any? = null,
    /** When set, the box is scanned through this table instead of calling [celsius] per pixel (identical results). */
    lut: com.openir.core.RawCelsiusLut? = null, epoch: Long = 0L,
) {
    val tl = Offset(dst.left + box.left * dst.width, dst.top + box.top * dst.height)
    val sz = Size((box.right - box.left) * dst.width, (box.bottom - box.top) * dst.height)
    drawRect(Color.Black, tl, sz, style = Stroke(4f * style.px))
    drawRect(RoiColor, tl, sz, style = Stroke(2f * style.px))
    val w = a.frame.profile.width; val h = a.frame.profile.height
    val st = if (lut != null) cache?.measure(a.frame.raw, w, h, box, radiometryKey, lut, epoch) ?: com.openir.core.RoiStats.measure(a.frame.raw, w, h, box, lut)
    else cache?.measure(a.frame.raw, w, h, box, radiometryKey, celsius) ?: com.openir.core.RoiStats.measure(a.frame.raw, w, h, box, celsius)
    val d = style.decimals
    val text = "Min ${st.minText(style.unit, d)}\nMax ${st.maxText(style.unit, d)}\nAvg ${st.avgText(style.unit, d)}\nΔT ${st.deltaText(style.unit, d)}"
    val layout = measurer.measure(text, overlayTextStyle(((12f * style.px / density) * fontScale).sp))
    val padX = 5f * style.px; val padY = 3f * style.px
    val bw = layout.size.width + 2 * padX; val bh = layout.size.height + 2 * padY
    val labelRight = minOf(dst.right, size.width - style.rightReserve)
    var by = tl.y + sz.height + 3f * style.px                       // below the box,
    if (by + bh > dst.bottom) by = (tl.y - bh - 3f * style.px)      // else above it,
    if (by < dst.top) by = tl.y + 3f * style.px                     // else inside it.
    val bx = tl.x.coerceIn(dst.left, (labelRight - bw).coerceAtLeast(dst.left))
    drawRoundRect(Color.Black.copy(alpha = 0.65f), Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px))
    drawRoundRect(RoiColor, Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px), style = Stroke(1f * style.px))
    drawText(layout, topLeft = Offset(bx + padX, by + padY))
}
