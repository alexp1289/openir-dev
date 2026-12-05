package com.openir.core

/** Minimum auto-span floor: stops auto-ranging from stretching harmless sensor noise over the whole colour bar. */
object AutoSpan {
    const val DEFAULT_FLOOR_C = 3.0f
    /** Selectable floors in Celsius spread (0 = Off). */
    val PRESETS_C = listOf(0f, 2f, 3f, 5f, 10f)

    /** Preset label in the active display unit. A spread is a difference, so °F scales by 9/5 with no offset. */
    fun label(unit: TempUnit, floorC: Float): String {
        if (floorC <= 0f) return "Off"
        val d = unit.deltaFromCelsius(floorC.toDouble())
        return formatFixed(d, if (d == kotlin.math.round(d)) 0 else 1) + (if (unit == TempUnit.KELVIN) " K" else unit.symbol)
    }

    /**
     * Display bounds for auto-ranging. When the frame spread is below [floorC] the range is widened symmetrically about
     * the midpoint so `max - min == floorC`; otherwise the raw bounds pass through. A locked span (frozen or manual)
     * and an Off floor always pass through untouched.
     */
    fun displayBounds(minC: Float, maxC: Float, floorC: Float, locked: Boolean): Pair<Float, Float> {
        if (locked || floorC <= 0f || maxC - minC >= floorC) return minC to maxC
        val mid = (minC + maxC) / 2f
        return (mid - floorC / 2f) to (mid + floorC / 2f)
    }
}
