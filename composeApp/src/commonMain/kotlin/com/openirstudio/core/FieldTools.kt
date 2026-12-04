package com.openirstudio.core

import kotlin.math.abs

/** Spot-to-spot temperature difference: dT = |S1 - S2| (Celsius in, so unit-independent). */
object SpotDelta {
    fun delta(s1C: Double, s2C: Double): Double = abs(s1C - s2C)

    /** A temperature *difference* in [unit] (no offset), e.g. "12.3°C", "22.1°F", "12.3 K". */
    fun format(unit: TempUnit, deltaC: Double, decimals: Int): String {
        val s = formatFixed(unit.deltaFromCelsius(deltaC), decimals)
        return if (unit == TempUnit.KELVIN) "$s K" else "$s${unit.symbol}"
    }
}

/**
 * High / low temperature alarm with hysteresis so a reading hovering at the limit does not flicker.
 * A limit of null is disabled. Feed it the scene max / min in Celsius once per frame.
 */
class ThresholdAlarm(private val hysteresisC: Double = 0.5) {
    var highActive = false; private set
    var lowActive = false; private set

    /** Returns true if the alarm state changed to active on this update for either limit (rising edge). */
    fun update(maxC: Double, minC: Double, highLimitC: Double?, lowLimitC: Double?): Boolean {
        val wasHigh = highActive; val wasLow = lowActive
        highActive = when {
            highLimitC == null -> false
            maxC >= highLimitC -> true
            maxC < highLimitC - hysteresisC -> false
            else -> highActive
        }
        lowActive = when {
            lowLimitC == null -> false
            minC <= lowLimitC -> true
            minC > lowLimitC + hysteresisC -> false
            else -> lowActive
        }
        return (highActive && !wasHigh) || (lowActive && !wasLow)
    }

    fun reset() { highActive = false; lowActive = false }
}
