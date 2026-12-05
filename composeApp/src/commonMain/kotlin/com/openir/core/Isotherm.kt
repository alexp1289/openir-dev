package com.openir.core

enum class IsothermMode(val label: String) { ABOVE("Above"), BELOW("Below") }

enum class IsothermColor(val label: String, val argb: Int) {
    NEON_GREEN("Neon green", 0xFF00FF66.toInt()),
    CYAN("Cyan", 0xFF00E5FF.toInt()),
    MAGENTA("Magenta", 0xFFFF00AA.toInt()),
}

/** Isotherm highlighting: pixels beyond a threshold are painted with a solid colour instead of the palette. */
object Isotherm {
    /** Threshold typed / shown in [unit] -> stored Celsius. */
    fun toCelsius(value: Double, unit: TempUnit): Double = when (unit) {
        TempUnit.CELSIUS -> value
        TempUnit.FAHRENHEIT -> (value - 32.0) * 5.0 / 9.0
        TempUnit.KELVIN -> value - 273.15
    }

    /** Stored Celsius threshold -> value shown in [unit]. */
    fun fromCelsius(c: Double, unit: TempUnit): Double = unit.fromCelsius(c)

    /** Moves the stored threshold by [delta] display units of [unit] (a ±1 °F step is 5/9 °C). */
    fun step(thresholdC: Double, unit: TempUnit, delta: Double): Double =
        toCelsius(fromCelsius(thresholdC, unit) + delta, unit).coerceIn(-100.0, 1000.0)

    /** HUD pill text, e.g. "ALARM > 60.0°C" / "ALARM < 41.0°F" (threshold shown in [unit]). */
    fun pillText(mode: IsothermMode, thresholdC: Double, unit: TempUnit, decimals: Int = 1) =
        "ALARM ${if (mode == IsothermMode.ABOVE) ">" else "<"} ${unit.format(thresholdC, decimals)}"

    /**
     * Raw cutoff for [thresholdC], given a monotonically increasing raw -> Celsius [celsiusOf] (full radiometry).
     * ABOVE (tempC >= threshold): smallest raw whose Celsius is >= threshold. BELOW (tempC <= threshold): smallest raw whose
     * Celsius is strictly > threshold, so every raw below the cut is <= threshold. Search range is the 16-bit sensor word.
     */
    fun cutRaw(mode: IsothermMode, thresholdC: Double, celsiusOf: (Int) -> Double): Int {
        var a = 0; var b = 65536
        while (a < b) {
            val m = (a + b) ushr 1
            val hit = if (mode == IsothermMode.ABOVE) celsiusOf(m) >= thresholdC else celsiusOf(m) > thresholdC
            if (hit) b = m else a = m + 1
        }
        return a
    }

    /** ABOVE paints raw >= [cutRaw]; BELOW paints raw < [cutRaw] (see [cutRaw] for the exact inclusive bounds). */
    fun matches(mode: IsothermMode, raw: Int, cutRaw: Int) = if (mode == IsothermMode.ABOVE) raw >= cutRaw else raw < cutRaw

    /** True when at least one pixel crosses the threshold (what makes the HUD pill pulse). */
    fun triggered(raw: IntArray, mode: IsothermMode, cutRaw: Int): Boolean { for (v in raw) if (matches(mode, v, cutRaw)) return true; return false }

    /** Overwrites matching pixels in [argb] with [color]; returns how many were painted. Never touches [raw]. */
    fun apply(raw: IntArray, argb: IntArray, mode: IsothermMode, cutRaw: Int, color: Int): Int {
        var n = 0
        for (i in raw.indices) if (matches(mode, raw[i], cutRaw)) { argb[i] = color; n++ }
        return n
    }
}
