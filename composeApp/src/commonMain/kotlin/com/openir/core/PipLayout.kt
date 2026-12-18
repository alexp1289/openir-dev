package com.openir.core

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.min

/**
 * Where the Picture-in-Picture window of the visible-light camera sits. Pure pixel math so it can be unit-tested without Compose.
 * The box is [MAX_WIDTH_FRACTION] of the width that is actually available (no more, no less), keeps the
 * camera image's exact aspect ratio, and docks in the lower-left corner above whatever the HUD currently occupies.
 */
object PipLayout {
    const val MAX_WIDTH_FRACTION = 0.25f
    const val MIN_WIDTH_DP = 96f
    const val MAX_WIDTH_DP = 360f
    /** Largest share of the free height the box may take, so it never crowds the thermal image on short landscape screens. */
    const val MAX_HEIGHT_FRACTION = 0.40f
    /** Below this width the window is too small to be useful, so it is not drawn at all. */
    const val MIN_USABLE_DP = 48f
    const val MARGIN_DP = 12f
    /** Space the "Show Controls" pill takes in the lower-right corner of Clean View (10 dp padding + 44 dp button). */
    const val SHOW_CONTROLS_CLEARANCE_DP = 54f

    /**
     * Height / width of the window. It depends only on the screen (4:3 on wide screens, 3:4 on tall ones), never on the lens, so the
     * window stays the same size whichever camera is picked; the image fills it with [fillSource] instead of changing its shape.
     */
    fun boxAspect(viewW: Float, viewH: Float): Float = if (viewW >= viewH) 0.75f else 4f / 3f

    /** The centered part of an [imgW] × [imgH] image that fills a [boxW] × [boxH] box with no stretching (the edges are trimmed, not squeezed). */
    fun fillSource(imgW: Float, imgH: Float, boxW: Float, boxH: Float): Rect {
        if (imgW <= 0f || imgH <= 0f || boxW <= 0f || boxH <= 0f) return Rect(0f, 0f, imgW, imgH)
        val boxAspect = boxW / boxH
        val imgAspect = imgW / imgH
        return if (imgAspect > boxAspect) { val w = imgH * boxAspect; Rect((imgW - w) / 2f, 0f, (imgW + w) / 2f, imgH) }
        else { val h = imgW / boxAspect; Rect(0f, (imgH - h) / 2f, imgW, (imgH + h) / 2f) }
    }

    /**
     * @param viewW view size in px
     * @param insets safe-area insets in px (left, top, right, bottom): system bars and cutouts
     * @param bottomClearancePx space from the safe-area bottom that the HUD bar, shutter row, or docked plots occupy right now
     * @param rightReservePx space at the right edge reserved for the scale bar and shutter rail
     * @param aspect box height / width, normally [boxAspect] (the same for every lens)
     * @return the box, or null when there is no room for a usable window
     */
    fun plan(
        viewW: Float, viewH: Float, density: Float,
        insetLeft: Float, insetTop: Float, insetRight: Float, insetBottom: Float,
        bottomClearancePx: Float, rightReservePx: Float, aspect: Float,
    ): Rect? {
        if (viewW <= 0f || viewH <= 0f || aspect <= 0f || density <= 0f) return null
        val margin = MARGIN_DP * density
        val availW = viewW - insetLeft - insetRight - rightReservePx - 2 * margin
        val availH = viewH - insetTop - insetBottom - bottomClearancePx - 2 * margin
        if (availW < 1f || availH < 1f) return null
        // Width is always exactly a quarter of the free width, whichever lens is selected; the height follows the lens's shape.
        // Only when that height would not fit the free space does the window shrink (keeping its shape) so it never overlaps the HUD.
        var w = availW * MAX_WIDTH_FRACTION
        w = min(w, availH / aspect)
        val h = w * aspect
        if (w < MIN_USABLE_DP * density || h < 1f) return null
        val left = insetLeft + margin
        val top = viewH - insetBottom - bottomClearancePx - margin - h
        return Rect(Offset(left, top), Size(w, h))
    }
}
