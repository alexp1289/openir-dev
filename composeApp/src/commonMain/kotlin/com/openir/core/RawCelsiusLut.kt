package com.openir.core

/**
 * A raw sensor count -> Celsius table for ONE radiometry setup (camera profile + gain + user calibration + environment).
 *
 * The full conversion (`Radiometry.celsius`) is cheap per call but not per pixel: scanning a 256x192 box through it 25 times a second
 * is ~1.2 million conversions a second. A table turns each pixel into one array read. It holds exactly the doubles the direct
 * conversion returns, so results are bit-for-bit identical; counts outside the table fall back to the direct conversion.
 *
 * Immutable once built, so it can be handed to a background thread. Build one per radiometry setup and rebuild only when that setup
 * changes (the same key as [com.openir.ui.OpenIrState.radiometryKey]); never per frame.
 */
class RawCelsiusLut private constructor(
    private val base: Int,
    private val table: DoubleArray,
    private val direct: (Int) -> Double,
) {
    /** Number of table entries (counts [base]..[base] + size - 1 are table reads). */
    val size: Int get() = table.size
    /** Lowest count covered by the table. */
    val minRaw: Int get() = base

    fun celsius(raw: Int): Double {
        val i = raw - base
        return if (i >= 0 && i < table.size) table[i] else direct(raw)
    }

    companion object {
        /** The native matrix is 16-bit counts, so the whole domain is 64 Ki entries (512 KB). */
        const val MAX_RAW = 65_535

        /**
         * Builds the table for counts [minRaw]..[maxRaw] from [direct]. [direct] must be pure and must not read live app state:
         * capture the profile, gain, calibration and environment in it, so a cached table never changes underneath its users.
         */
        fun build(minRaw: Int = 0, maxRaw: Int = MAX_RAW, direct: (Int) -> Double): RawCelsiusLut {
            require(maxRaw >= minRaw) { "empty table" }
            return RawCelsiusLut(minRaw, DoubleArray(maxRaw - minRaw + 1) { direct(minRaw + it) }, direct)
        }
    }
}
