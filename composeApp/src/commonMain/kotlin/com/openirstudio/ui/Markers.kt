package com.openirstudio.ui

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
import com.openirstudio.core.FrameAnalysis
import com.openirstudio.core.Marker
import com.openirstudio.core.Palette
import com.openirstudio.core.TempUnit

class MarkerStyle(
    val unit: TempUnit, val decimals: Int,
    val center: Boolean, val hot: Boolean, val cold: Boolean, val avg: Boolean,
    /** Pixels per "dp" so overlays scale with DPI on screen and with image size in snapshots. */
    val px: Float,
    /** Pixels at the right edge of the view occupied by the scale bar; labels never render behind it. */
    val rightReserve: Float = 0f,
)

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
        val layout = measurer.measure(text, TextStyle(color = Color.White, fontSize = fs))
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
        val layout = measurer.measure(t(a.center), TextStyle(color = Color.White, fontSize = fs))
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
        val l = measurer.measure(text, TextStyle(color = Color.White, fontSize = fs))
        val x = (rect.left - l.size.width - 6f * style.px).coerceAtLeast(0f)
        val y = if (top) rect.top else rect.bottom - l.size.height
        drawRoundRect(Color.Black.copy(alpha = 0.55f), Offset(x - 3f * style.px, y - 1f), Size(l.size.width + 6f * style.px, l.size.height + 2f), CornerRadius(5f * style.px))
        drawText(l, topLeft = Offset(x, y))
    }
}
