package com.openir.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerId
import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.SpotSet
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Spots-mode gesture for one press ([down] already received):
 *  - on a spot: drag moves it; a tap or long-press removes it;
 *  - on empty image: a tap adds a spot (max [SpotSet.MAX]); dragging draws the ROI box;
 *  - mouse right-click clears everything.
 * All positions go through the fitted rectangle [ScalePlan.dst], so letterbox bars never receive spots.
 */
internal suspend fun AwaitPointerEventScope.measureGesture(down: PointerInputChange, secondary: Boolean, plan: ScalePlan, state: OpenIrState, density: Float) {
    fun norm(p: Offset) = NormPoint(((p.x - plan.dst.left) / plan.dst.width).coerceIn(0f, 1f), ((p.y - plan.dst.top) / plan.dst.height).coerceIn(0f, 1f))
    if (secondary) { state.clearAllMeasurements(); return }
    if (!plan.dst.contains(down.position)) return
    val start = norm(down.position)
    fun screen(q: NormPoint) = Offset(plan.dst.left + q.x * plan.dst.width, plan.dst.top + q.y * plan.dst.height)
    // Hit radius is in pixels (isotropic), nearest spot wins.
    val hit = state.spots.points.indices
        .map { it to (screen(state.spots.points[it]) - down.position).getDistance() }
        .filter { it.second <= 28f * density }.minByOrNull { it.second }?.first ?: -1
    val slop = viewConfiguration.touchSlop
    val id: PointerId = down.id

    // Phase 1: wait for release (tap), slop exceeded (drag) or, on a spot, the long-press timeout.
    var released = false; var dragging = false
    val timedOut = withTimeoutOrNull(if (hit >= 0) viewConfiguration.longPressTimeoutMillis else Long.MAX_VALUE) {
        while (true) {
            val ev = awaitPointerEvent()
            val c = ev.changes.firstOrNull { it.id == id } ?: return@withTimeoutOrNull
            if (ev.changes.size > 1) return@withTimeoutOrNull
            if (!c.pressed) { released = true; return@withTimeoutOrNull }
            if ((c.position - down.position).getDistance() > slop) { dragging = true; return@withTimeoutOrNull }
        }
    } == null
    if (timedOut && hit >= 0) { state.spots = state.spots.removeAt(hit); return }          // long-press removes
    if (released) {
        if (hit >= 0) state.spots = state.spots.removeAt(hit)                              // tap on a spot removes
        else if (state.spots.isFull) state.toast = "Up to ${SpotSet.MAX} spots. Tap a spot to remove it."
        else state.spots = state.spots.add(start)
        return
    }
    if (!dragging) return

    // Phase 2: drag a spot, or rubber-band the ROI box.
    while (true) {
        val ev = awaitPointerEvent()
        val c = ev.changes.firstOrNull { it.id == id } ?: return
        if (ev.changes.size > 1) return
        val p = norm(c.position)
        if (hit >= 0) state.spots = state.spots.move(hit, p) else state.roi = RoiBox(start, p)
        c.consume()
        if (!c.pressed) {
            val r = state.roi
            // A box smaller than a few pixels is an accident, not a measurement.
            if (hit < 0 && r != null && (r.right - r.left) * plan.dst.width < 6f * density && (r.bottom - r.top) * plan.dst.height < 6f * density) state.roi = null
            return
        }
    }
}
