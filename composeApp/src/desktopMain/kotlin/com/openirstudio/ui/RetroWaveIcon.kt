package com.openirstudio.ui

import androidx.compose.ui.geometry.Offset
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

        val brackets = Path().apply {
            moveTo(24 * s, 34 * s); lineTo(24 * s, 24 * s); lineTo(34 * s, 24 * s)
            moveTo(74 * s, 24 * s); lineTo(84 * s, 24 * s); lineTo(84 * s, 34 * s)
            moveTo(84 * s, 74 * s); lineTo(84 * s, 84 * s); lineTo(74 * s, 84 * s)
            moveTo(34 * s, 84 * s); lineTo(24 * s, 84 * s); lineTo(24 * s, 74 * s)
        }
        drawPath(brackets, navy, style = round(5f))
        for ((a, b) in listOf(
            p(54f, 24f) to p(54f, 29f), p(54f, 79f) to p(54f, 84f),
            p(24f, 54f) to p(29f, 54f), p(79f, 54f) to p(84f, 54f),
        )) drawLine(navy, a, b, strokeWidth = 5f * s, cap = StrokeCap.Round)

        drawCircle(Color(0xFF1A73E8), 18f * s, p(54f, 54f), style = round(5f))
        drawCircle(Color(0xFFD81B60), 11f * s, p(54f, 54f), style = round(5f))
        drawCircle(Color(0xFFFF5722), 6f * s, p(54f, 54f), style = Fill)

        val wave = Path().apply {
            moveTo(27 * s, 54 * s)
            cubicTo(32 * s, 44 * s, 38 * s, 44 * s, 43 * s, 54 * s)
            cubicTo(48 * s, 64 * s, 54 * s, 64 * s, 59 * s, 54 * s)
            cubicTo(64 * s, 44 * s, 70 * s, 44 * s, 75 * s, 54 * s)
            cubicTo(79 * s, 58 * s, 79 * s, 58 * s, 81 * s, 54 * s)
        }
        drawPath(wave, Color(0xFFFF4081), style = round(4f))

        drawLine(Color.White, p(54f, 51.5f), p(54f, 56.5f), strokeWidth = 2f * s, cap = StrokeCap.Round)
        drawLine(Color.White, p(51.5f, 54f), p(56.5f, 54f), strokeWidth = 2f * s, cap = StrokeCap.Round)
    }
}
