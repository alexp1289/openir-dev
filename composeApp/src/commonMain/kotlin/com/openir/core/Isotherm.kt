package com.openir.core

enum class IsothermMode(val label: String) { ABOVE("Above"), BELOW("Below") }

enum class IsothermColor(val label: String, val argb: Int) {
    NEON_GREEN("Neon green", 0xFF39FF14.toInt()),
    CYAN("Cyan", 0xFF00FFFF.toInt()),
    MAGENTA("Magenta", 0xFFFF00FF.toInt()),
    WHITE("White", 0xFFFFFFFF.toInt()),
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

    /** [cutRaw] is the smallest raw count whose Celsius is >= the threshold: ABOVE paints raw >= cut, BELOW paints raw < cut. */
    fun matches(mode: IsothermMode, raw: Int, cutRaw: Int) = if (mode == IsothermMode.ABOVE) raw >= cutRaw else raw < cutRaw

    /** Overwrites matching pixels in [argb] with [color]; returns how many were painted. Never touches [raw]. */
    fun apply(raw: IntArray, argb: IntArray, mode: IsothermMode, cutRaw: Int, color: Int): Int {
        var n = 0
        for (i in raw.indices) if (matches(mode, raw[i], cutRaw)) { argb[i] = color; n++ }
        return n
    }
}
