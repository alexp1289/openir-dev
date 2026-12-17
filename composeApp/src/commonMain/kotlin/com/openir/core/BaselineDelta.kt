package com.openir.core

import kotlin.math.abs
import kotlin.math.max

/**
 * Baseline ΔT view: the image is colored by how much each pixel changed since the moment the baseline was captured
 * (now − baseline, in calibrated °C). Display only: spots, ROI, min/max, CSV and saved matrices keep reading absolute temperatures.
 * Zero in the middle of the palette, warmer than baseline toward the hot end, cooler toward the cold end.
 */
object BaselineDelta {
    /** The half-range never shrinks below this, so sensor noise is not stretched into a rainbow. */
    const val MIN_HALF_C = 1.0f

    /** Writes `now − base` into [out] and returns the largest absolute change. */
    fun diff(now: FloatArray, base: FloatArray, out: FloatArray): Float {
        var m = 0f
        for (i in base.indices) { val d = now[i] - base[i]; out[i] = d; val a = abs(d); if (a > m) m = a }
        return m
    }

    /** Next smoothed half-range: follows [peak] (largest |ΔT| this frame), at least [MIN_HALF_C]; first frame snaps. */
    fun nextHalf(prev: Float, peak: Float): Float {
        val target = max(peak, MIN_HALF_C)
        return if (prev <= 0f) target else prev + (target - prev) * 0.15f
    }

    /** Maps −[half]..+[half] onto the 256-entry [lut]; 0 ΔT lands on the middle entry. */
    fun colorize(diff: FloatArray, half: Float, lut: IntArray, out: IntArray) {
        val h = max(half, MIN_HALF_C)
        for (i in diff.indices) {
            val idx = (((diff[i] + h) / (2f * h)) * 255f).toInt().coerceIn(0, 255)
            out[i] = lut[idx]
        }
    }

    /** "+2.0°C" / "-2.0°C": signed temperature difference in [unit] (no °F offset). */
    fun signed(unit: TempUnit, deltaC: Double, decimals: Int): String {
        val s = SpotDelta.format(unit, abs(deltaC), decimals)
        return (if (deltaC < 0) "-" else "+") + s
    }
}
