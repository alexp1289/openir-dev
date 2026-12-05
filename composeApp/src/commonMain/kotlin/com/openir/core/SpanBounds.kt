package com.openir.core

/** User-entered colour-bar bounds. Stored in Celsius whatever the display unit is. */
data class SpanBounds(val minC: Double, val maxC: Double) {
    companion object {
        /** Smallest accepted spread: 0.5 °C (= 0.9 °F = 0.5 K); the dialog states it as 0.5 °C / 1 °F. */
        const val MIN_SPREAD_C = 0.5
        private const val F_SPREAD_C = 1.0 * 5.0 / 9.0 // 1 °F expressed as a Celsius difference

        /** Minimum spread in Celsius for a display unit (1 °F in Fahrenheit, otherwise 0.5). */
        fun minSpreadC(unit: TempUnit) = if (unit == TempUnit.FAHRENHEIT) F_SPREAD_C else MIN_SPREAD_C

        fun toCelsius(unit: TempUnit, v: Double) = when (unit) {
            TempUnit.CELSIUS -> v
            TempUnit.FAHRENHEIT -> (v - 32.0) * 5.0 / 9.0
            TempUnit.KELVIN -> v - 273.15
        }

        /** Validates values typed in [unit]; null when either is missing / not finite or the spread is too small. */
        fun fromUnit(unit: TempUnit, min: Double?, max: Double?): SpanBounds? {
            if (min == null || max == null || !min.isFinite() || !max.isFinite()) return null
            val lo = toCelsius(unit, min); val hi = toCelsius(unit, max)
            // 1e-9 tolerance so exactly 1 °F (or 0.5 °C) survives the round trip.
            return if (hi - lo >= minSpreadC(unit) - 1e-9) SpanBounds(lo, hi) else null
        }

        fun parse(unit: TempUnit, min: String, max: String) = fromUnit(unit, parseNumber(min), parseNumber(max))

        fun parseNumber(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * Moves one endpoint by [deltaC] (a temperature difference in Celsius; positive = warmer), leaving the other fixed.
     * The moved bound stops [minSpreadC] short of the other one, so the span can never invert or collapse.
     */
    fun dragged(maxEnd: Boolean, deltaC: Double, minSpreadC: Double = MIN_SPREAD_C): SpanBounds {
        if (!deltaC.isFinite()) return this
        return if (maxEnd) SpanBounds(minC, maxOf(maxC + deltaC, minC + minSpreadC))
        else SpanBounds(minOf(minC + deltaC, maxC - minSpreadC), maxC)
    }

    /** Bounds as text in [unit] (no symbol), for pre-filling the dialog fields. */
    fun minText(unit: TempUnit, decimals: Int = 1) = unit.format(minC, decimals, withSymbol = false)
    fun maxText(unit: TempUnit, decimals: Int = 1) = unit.format(maxC, decimals, withSymbol = false)
}

/** Glyph shown on a colour-bar endpoint button: ▲ / ▼ while the span is locked, the up-down cue "⇅" in Auto. */
fun spanEndpointCue(locked: Boolean, maxEnd: Boolean): String = if (!locked) "\u21C5" else if (maxEnd) "\u25B2" else "\u25BC"
