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

/** Open IR Studio icon (thermal bullseye, lime heat-wave, white reticle), drawn on a 1932-unit reference grid. */
class RetroWaveIconPainter : Painter() {
    override val intrinsicSize: Size = Size(256f, 256f)

    override fun DrawScope.onDraw() {
        val s = size.minDimension / 1932f
        val c = Offset(966f * s, 966f * s)

        drawRect(Color(0xFFF8F9FA))

        drawCircle(Color(0xFF1F6FD8), 724f * s, c, style = Fill)
        drawCircle(Color(0xFFDB1B6F), 529f * s, c, style = Fill)
        drawCircle(Color(0xFFFF4B21), 311f * s, c, style = Fill)

        val wave = Path().apply {
            moveTo(187f * s, 966f * s)
            lineTo(270f * s, 966f * s)
            lineTo(375f * s, 710f * s)
            lineTo(558f * s, 1205f * s)
            lineTo(715f * s, 720f * s)
            lineTo(968f * s, 1375f * s)
            lineTo(1118f * s, 962f * s)
            lineTo(1290f * s, 962f * s)
            lineTo(1380f * s, 730f * s)
            lineTo(1555f * s, 1230f * s)
            lineTo(1640f * s, 966f * s)
            lineTo(1743f * s, 966f * s)
        }
        drawPath(wave, Color(0xFFCCFF00), style = Stroke(52f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))

        drawLine(Color.White, Offset(c.x, c.y - 58f * s), Offset(c.x, c.y + 58f * s), strokeWidth = 28f * s, cap = StrokeCap.Round)
        drawLine(Color.White, Offset(c.x - 58f * s, c.y), Offset(c.x + 58f * s, c.y), strokeWidth = 28f * s, cap = StrokeCap.Round)
    }
}
