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
