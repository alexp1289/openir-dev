package com.openirstudio.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter

/** "Retro-Wave" thermal reticle, drawn on a 108-unit grid (same geometry as the Android adaptive icon). */
class RetroWaveIconPainter : Painter() {
    override val intrinsicSize: Size = Size(256f, 256f)

    override fun DrawScope.onDraw() {
        val s = size.minDimension / 108f
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val navy = Color(0xFF1E1B4B)
        val round = { w: Float -> Stroke(w * s, cap = StrokeCap.Round, join = StrokeJoin.Round) }

        drawRect(Color(0xFFF8F9FA))

        fun arc(cx: Float, cy: Float, r: Float) = Rect(Offset((cx - r) * s, (cy - r) * s), Size(2 * r * s, 2 * r * s))
        val brackets = Path().apply {
            // Corner radius 5, leg 6.5, box x/y 32..76.
            moveTo(32 * s, 43.5f * s); lineTo(32 * s, 37 * s)
            arcTo(arc(37f, 37f, 5f), 180f, 90f, false); lineTo(43.5f * s, 32 * s)
            moveTo(64.5f * s, 32 * s); lineTo(71 * s, 32 * s)
            arcTo(arc(71f, 37f, 5f), 270f, 90f, false); lineTo(76 * s, 43.5f * s)
            moveTo(76 * s, 64.5f * s); lineTo(76 * s, 71 * s)
            arcTo(arc(71f, 71f, 5f), 0f, 90f, false); lineTo(64.5f * s, 76 * s)
            moveTo(43.5f * s, 76 * s); lineTo(37 * s, 76 * s)
            arcTo(arc(37f, 71f, 5f), 90f, 90f, false); lineTo(32 * s, 64.5f * s)
        }
        drawPath(brackets, navy, style = round(3.2f))
        for ((a, b) in listOf(
            p(54f, 29f) to p(54f, 34f), p(54f, 74f) to p(54f, 79f),
            p(29f, 54f) to p(34f, 54f), p(74f, 54f) to p(79f, 54f),
        )) drawLine(navy, a, b, strokeWidth = 3.2f * s, cap = StrokeCap.Round)

        drawCircle(Color(0xFF1A73E8), 14.5f * s, p(54f, 54f), style = Fill)
        drawCircle(Color(0xFFD81B60), 10.5f * s, p(54f, 54f), style = Fill)
        drawCircle(Color(0xFFFF5722), 6.5f * s, p(54f, 54f), style = Fill)

        val wave = Path().apply {
            moveTo(32 * s, 54 * s)
            cubicTo(34 * s, 48 * s, 40 * s, 48 * s, 43 * s, 54 * s)
            cubicTo(46 * s, 62 * s, 62 * s, 62 * s, 65 * s, 54 * s)
            cubicTo(68 * s, 48 * s, 74 * s, 48 * s, 76 * s, 54 * s)
        }
        drawPath(wave, Color(0xFFFF4081), style = round(2.8f))

        drawLine(Color.White, p(54f, 51.5f), p(54f, 56.5f), strokeWidth = 1.8f * s, cap = StrokeCap.Round)
        drawLine(Color.White, p(51.5f, 54f), p(56.5f, 54f), strokeWidth = 1.8f * s, cap = StrokeCap.Round)
    }
}
