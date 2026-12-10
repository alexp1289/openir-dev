package com.openir.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import com.openir.core.LineGeometry
import com.openir.core.LineProbe
import com.openir.core.NormPoint

/**
 * Line-tool gesture for one press ([down] already received), entered from [measureGesture] while the tool chip is on "Line":
 *  - on an end handle: drag moves that endpoint;
 *  - on the segment body: press / drag scrubs the shared cursor (the plot follows);
 *  - on empty image: drag draws a new line; a tap removes the existing line (or hints how to draw one).
 * Everything is mapped through the fitted rectangle [ScalePlan.dst], so letterbox bars never receive points.
 */
internal suspend fun AwaitPointerEventScope.lineGesture(down: PointerInputChange, plan: ScalePlan, state: OpenIrState, density: Float) {
    val dst = plan.dst
    fun norm(p: Offset) = NormPoint(((p.x - dst.left) / dst.width).coerceIn(0f, 1f), ((p.y - dst.top) / dst.height).coerceIn(0f, 1f))
    val cur = state.line
    val grab = 28f * density
    var handle = -1; var scrub = false
    if (cur != null) {
        val ax = dst.left + cur.a.x * dst.width; val ay = dst.top + cur.a.y * dst.height
        val bx = dst.left + cur.b.x * dst.width; val by = dst.top + cur.b.y * dst.height
        val dA = Offset(ax, ay).minus(down.position).getDistance(); val dB = Offset(bx, by).minus(down.position).getDistance()
        if (minOf(dA, dB) <= grab) handle = if (dA <= dB) 0 else 1
        else if (LineGeometry.distanceToSegment(down.position.x, down.position.y, ax, ay, bx, by) <= 20f * density) scrub = true
    }
    val id = down.id

    if (scrub && cur != null) {
        fun setCursor(p: Offset) {
            val l = state.line ?: return
            state.lineCursor = LineGeometry.project(p.x, p.y, dst.left + l.a.x * dst.width, dst.top + l.a.y * dst.height, dst.left + l.b.x * dst.width, dst.top + l.b.y * dst.height)
        }
        setCursor(down.position)
        while (true) {
            val c = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return
            if (!c.pressed) return
            setCursor(c.position); c.consume()
        }
    }

    val slop = viewConfiguration.touchSlop
    if (handle < 0) {
        // Empty image: a release before the slop is a tap; moving past it starts a new line from the press point.
        while (true) {
            val ev = awaitPointerEvent()
            val c = ev.changes.firstOrNull { it.id == id } ?: return
            if (ev.changes.size > 1) return
            if (!c.pressed) {
                if (!dst.contains(down.position)) return
                if (cur != null) state.clearLine("tapped away") else state.toast = "Drag across the image to draw a line"
                return
            }
            if ((c.position - down.position).getDistance() > slop) break
        }
        if (!dst.contains(down.position)) return
    }

    val start = norm(down.position)
    while (true) {
        val ev = awaitPointerEvent()
        val c = ev.changes.firstOrNull { it.id == id } ?: return
        if (ev.changes.size > 1) return
        val p = norm(c.position)
        val next: LineProbe = when (handle) {
            0 -> cur!!.withA(p)
            1 -> cur!!.withB(p)
            else -> LineProbe(start, p)
        }
        val old = state.line
        if (old == null || old.a != next.a || old.b != next.b) { // skip no-op writes: they would invalidate the plot for nothing
            state.line = next
            if (handle < 0) state.lineCursor = null
        }
        c.consume()
        if (!c.pressed) {
            val l = state.line
            // A segment shorter than a few pixels is an accident, not a measurement.
            if (handle < 0 && l != null) {
                if (Offset((l.b.x - l.a.x) * dst.width, (l.b.y - l.a.y) * dst.height).getDistance() < 6f * density) {
                    state.clearLine(reason = null); com.openir.diag.FeatureDiagnostics.lineTooShort()
                } else state.noteLineDrawn()
            }
            return
        }
    }
}
