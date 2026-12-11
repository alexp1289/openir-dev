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
import androidx.compose.ui.unit.sp
import com.openir.core.LineProbe
import com.openir.core.LineProfile

internal val LineColor = Color(0xFF4FC3F7)
private val LineMaxColor = Color(0xFFFF5252)
private val LineMinColor = Color(0xFF40C4FF)

/** Screen position of the centre of native pixel ([px], [py]) inside the fitted rectangle [dst] of a [w] x [h] matrix. */
private fun pixelCentre(dst: Rect, px: Int, py: Int, w: Int, h: Int) = Offset(dst.left + (px + 0.5f) / w * dst.width, dst.top + (py + 0.5f) / h * dst.height)

/**
 * Draws the line probe over the thermal image: the segment, two draggable end handles, min / max markers at the sampled pixels and a
 * compact Avg / ΔT / Min / Max pill. [cursor] (0..1 along the line) is drawn on screen only; saved media pass null so exports stay clean.
 * All positions go through the fitted rectangle [dst] and the active sensor size, never a fixed resolution.
 */
fun DrawScope.drawLineProbe(probe: LineProbe, profile: LineProfile, w: Int, h: Int, dst: Rect, style: MarkerStyle, measurer: TextMeasurer, cursor: Float? = null) {
    val a = Offset(dst.left + probe.a.x * dst.width, dst.top + probe.a.y * dst.height)
    val b = Offset(dst.left + probe.b.x * dst.width, dst.top + probe.b.y * dst.height)
    drawLine(Color.Black, a, b, 4f * style.px)
    drawLine(LineColor, a, b, 2f * style.px)
    drawCircle(Color.Black, 6f * style.px, a); drawCircle(LineColor, 4.5f * style.px, a, style = Stroke(2f * style.px))
    drawCircle(Color.Black, 6f * style.px, b); drawCircle(LineColor, 4.5f * style.px, b, style = Stroke(2f * style.px))
    if (profile.count > 1) {
        val mx = pixelCentre(dst, profile.xs[profile.maxIndex], profile.ys[profile.maxIndex], w, h)
        val mn = pixelCentre(dst, profile.xs[profile.minIndex], profile.ys[profile.minIndex], w, h)
        drawCircle(Color.Black, 5f * style.px, mx); drawCircle(LineMaxColor, 3.5f * style.px, mx)
        drawCircle(Color.Black, 5f * style.px, mn); drawCircle(LineMinColor, 3.5f * style.px, mn)
    }
    cursor?.let { f ->
        val i = profile.indexAt(f)
        val c = pixelCentre(dst, profile.xs[i], profile.ys[i], w, h)
        drawCircle(Color.Black, 7f * style.px, c); drawCircle(Color.White, 5f * style.px, c, style = Stroke(2f * style.px))
    }
    val d = style.decimals
    // Two short rows keep the pill narrow on phones: the headline (Avg, ΔT) first, then the extremes.
    val text = "Avg ${profile.avgText(style.unit, d)}  ΔT ${profile.deltaText(style.unit, d)}\nMin ${profile.minText(style.unit, d)}  Max ${profile.maxText(style.unit, d)}"
    val layout = measurer.measure(text, TextStyle(color = Color.White, fontSize = ((12f * style.px / density) * fontScale).sp), maxLines = 2, softWrap = false)
    val padX = 5f * style.px; val padY = 3f * style.px
    val bw = layout.size.width + 2 * padX; val bh = layout.size.height + 2 * padY
    val labelRight = minOf(dst.right, size.width - style.rightReserve)
    val mid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    // Below the midpoint, else above it; always inside the thermal viewport and clear of the scale bar.
    var by = mid.y + 10f * style.px
    if (by + bh > dst.bottom) by = mid.y - 10f * style.px - bh
    val bx = (mid.x - bw / 2f).coerceIn(dst.left, (labelRight - bw).coerceAtLeast(dst.left))
    by = by.coerceIn(dst.top, (dst.bottom - bh).coerceAtLeast(dst.top))
    drawRoundRect(Color.Black.copy(alpha = 0.65f), Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px))
    drawRoundRect(LineColor, Offset(bx, by), Size(bw, bh), CornerRadius(6f * style.px), style = Stroke(1f * style.px))
    drawText(layout, topLeft = Offset(bx + padX, by + padY))
}
