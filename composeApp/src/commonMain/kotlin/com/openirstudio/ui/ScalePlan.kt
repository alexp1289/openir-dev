package com.openirstudio.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.openirstudio.settings.ScalingMode
import kotlin.math.min

enum class UpscaleTier(val label: String) { GPU("GPU sharpen"), BICUBIC("Bicubic"), NEAREST("Nearest") }

/**
 * Display-aware, non-destructive scaling plan. The thermal image keeps the sensor's exact aspect ratio
 * (letterboxed in black); measurements never use the scaled image.
 */
class ScalePlan(val dst: Rect, val fit: Float, val cap: Float, val tier: UpscaleTier) {
    /** Highest safe diagnostic multiplier actually applied (never beyond the cap). */
    val multiplier get() = min(fit, cap)
    /** Sharpening fades out once the view needs more than the safe cap, so no detail is invented. */
    val sharpenStrength get() = (0.5f * (cap / fit).coerceAtMost(1f)).coerceIn(0f, 0.5f)
    val scale get() = dst.width / srcWidth
    var srcWidth: Float = 1f
        internal set
}

fun safeScaleCap(viewWidthPx: Float, viewHeightPx: Float, density: Float): Float {
    val shortDp = min(viewWidthPx, viewHeightPx) / density
    return when {
        shortDp < 480f -> 2f   // compact phone
        shortDp < 900f -> 3f   // tablet / laptop
        else -> 4f             // large desktop monitor
    }
}

fun planScale(viewW: Float, viewH: Float, density: Float, srcW: Int, srcH: Int, mode: ScalingMode, gpuAvailable: Boolean): ScalePlan {
    val fit = min(viewW / srcW, viewH / srcH).coerceAtLeast(0.01f)
    val dw = srcW * fit; val dh = srcH * fit
    val dst = Rect(Offset((viewW - dw) / 2f, (viewH - dh) / 2f), Size(dw, dh))
    val tier = when (mode) {
        ScalingMode.CRISP -> UpscaleTier.NEAREST
        ScalingMode.SMOOTH -> UpscaleTier.BICUBIC
        ScalingMode.AUTO -> if (gpuAvailable && fit > 1f) UpscaleTier.GPU else UpscaleTier.BICUBIC
    }
    return ScalePlan(dst, fit, safeScaleCap(viewW, viewH, density), tier).also { it.srcWidth = srcW.toFloat() }
}

/**
 * Clamps a sensor-space spot so it (and its label) stay inside the visible thermal image and clear of the
 * right-edge temperature scale bar, which occupies the last [rightReservePx] pixels of the view.
 */
fun clampSpotToVisible(x: Int, y: Int, dst: Rect, viewWidthPx: Float, rightReservePx: Float, srcW: Int, srcH: Int, markerPx: Float = 0f): Pair<Int, Int> {
    val usableRight = minOf(dst.right, viewWidthPx - rightReservePx) - markerPx
    val maxX = (((usableRight - dst.left) / dst.width * srcW).toInt() - 1).coerceIn(0, srcW - 1)
    return x.coerceIn(0, maxX) to y.coerceIn(0, srcH - 1)
}

/** Sensor pixel (column, row) under a view-space point, or null when the point is in the letterbox / pillarbox bars. */
fun ScalePlan.viewToSensor(p: Offset, srcW: Int, srcH: Int): Pair<Int, Int>? {
    if (!dst.contains(p)) return null
    val x = ((p.x - dst.left) / dst.width * srcW).toInt().coerceIn(0, srcW - 1)
    val y = ((p.y - dst.top) / dst.height * srcH).toInt().coerceIn(0, srcH - 1)
    return x to y
}

/** View-space centre of sensor pixel (x, y): the inverse of [viewToSensor], used to place overlays pixel-accurately. */
fun ScalePlan.sensorToView(x: Int, y: Int, srcW: Int, srcH: Int): Offset =
    Offset(dst.left + (x + 0.5f) / srcW * dst.width, dst.top + (y + 0.5f) / srcH * dst.height)
