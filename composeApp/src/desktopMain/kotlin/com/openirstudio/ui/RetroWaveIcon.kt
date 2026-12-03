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
        val round = { w: Float -> Stroke(w * s, cap = StrokeCap.Round, join = StrokeJoin.Round) }

        drawRect(Color(0xFFF8F9FA))

        drawCircle(Color(0xFF1A73E8), 20f * s, p(54f, 54f), style = Fill)
        drawCircle(Color(0xFFD81B60), 14f * s, p(54f, 54f), style = Fill)
        drawCircle(Color(0xFFFF5722), 8f * s, p(54f, 54f), style = Fill)

        val wave = Path().apply {
            moveTo(28 * s, 54 * s)
            cubicTo(30 * s, 46 * s, 37 * s, 46 * s, 40 * s, 54 * s)
            cubicTo(44 * s, 66 * s, 64 * s, 66 * s, 68 * s, 54 * s)
            cubicTo(71 * s, 46 * s, 78 * s, 46 * s, 80 * s, 54 * s)
        }
        drawPath(wave, Color(0xFFFF4081), style = round(3.5f))

        drawLine(Color.White, p(54f, 50.8f), p(54f, 57.2f), strokeWidth = 2.4f * s, cap = StrokeCap.Round)
        drawLine(Color.White, p(50.8f, 54f), p(57.2f, 54f), strokeWidth = 2.4f * s, cap = StrokeCap.Round)
    }
}
