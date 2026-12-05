package com.openir.core

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

enum class TempUnit(val symbol: String) {
    CELSIUS("°C"), FAHRENHEIT("°F"), KELVIN("K");

    fun fromCelsius(c: Double) = when (this) { CELSIUS -> c; FAHRENHEIT -> c * 9.0 / 5.0 + 32.0; KELVIN -> c + 273.15 }
    /** A value typed / shown in this unit -> Celsius (inverse of [fromCelsius]). */
    fun toCelsius(v: Double) = when (this) { CELSIUS -> v; FAHRENHEIT -> (v - 32.0) * 5.0 / 9.0; KELVIN -> v - 273.15 }
    /** Temperature *difference* conversion (no offset). */
    fun deltaFromCelsius(d: Double) = if (this == FAHRENHEIT) d * 9.0 / 5.0 else d

    fun format(celsius: Double, decimals: Int = 1, withSymbol: Boolean = true): String {
        val v = fromCelsius(celsius)
        val s = formatFixed(v, decimals)
        return if (withSymbol) if (this == KELVIN) "$s K" else "$s$symbol" else s
    }
}

fun formatFixed(v: Double, decimals: Int): String {
    if (decimals <= 0) return v.let { kotlin.math.round(it).toLong().toString() }
    val f = 10.0.pow(decimals)
    val r = kotlin.math.round(kotlin.math.abs(v) * f).toLong()
    val whole = r / f.toLong(); val frac = (r % f.toLong()).toString().padStart(decimals, '0')
    return (if (v < 0 && r != 0L) "-" else "") + "$whole.$frac"
}

/** Optional per-camera/per-gain user fine tuning: T_cal = slope * T_factory + offset. Default is identity. */
data class Calibration(val slope: Double = 1.0, val offsetC: Double = 0.0) {
    val isDefault get() = slope == 1.0 && offsetC == 0.0
    fun apply(factoryC: Double) = slope * factoryC + offsetC

    companion object {
        /** 1-point: keep the current slope, shift the offset so [measuredC] reads [referenceC]. */
        fun fromOnePoint(measuredC: Double, referenceC: Double, slope: Double = 1.0) = Calibration(slope, referenceC - slope * measuredC)

        /** 2-point: two (measured, reference) pairs. Null when the points are too close to define a slope. */
        fun fromTwoPoints(m1: Double, r1: Double, m2: Double, r2: Double): Calibration? {
            if (abs(m2 - m1) < 2.0) return null
            val slope = (r2 - r1) / (m2 - m1)
            if (slope < 0.5 || slope > 2.0) return null
            return Calibration(slope, r1 - slope * m1)
        }
    }
}

/** Emissivity / environment compensation relative to the factory assumption (emissivity 0.95). */
data class Environment(
    val emissivity: Double = FACTORY_EMISSIVITY,
    val reflectedC: Double = DEFAULT_REFLECTED_C,
    val distanceM: Double = 1.0,
    val humidityPct: Double = 50.0,
) {
    val isDefault get() = this == Environment()

    /** Identity at defaults. Otherwise re-solves the grey-body equation (T^4 proxy) for the new emissivity. */
    fun compensate(factoryC: Double): Double {
        if (isDefault) return factoryC
        val tf = factoryC + 273.15
        val tr = reflectedC + 273.15
        val e = emissivity.coerceIn(0.05, 1.0)
        // Sensor signal assumed ε0*Tf^4 + (1-ε0)*Tr^4; solve for object radiance with the user's ε.
        var w = (FACTORY_EMISSIVITY * tf.pow(4) + (e - FACTORY_EMISSIVITY) * tr.pow(4)) / e
        // Approximate atmospheric transmittance relative to the factory reference (1 m, 50 % RH).
        w /= transmittance(distanceM, humidityPct) / transmittance(1.0, 50.0)
        return w.coerceAtLeast(1.0).pow(0.25) - 273.15
    }

    private fun transmittance(d: Double, rh: Double) = exp(-0.0030 * d * (0.5 + rh / 100.0))

    companion object {
        const val FACTORY_EMISSIVITY = 0.95
        /** Default reflected ambient temperature. It only changes readings once emissivity differs from the factory 0.95. */
        const val DEFAULT_REFLECTED_C = 22.0
        val presets = listOf("Matte Tape / PCB" to 0.95, "Skin" to 0.98, "Oxidized Metal" to 0.80, "Bare Solder / Copper" to 0.15)
    }
}

/** Raw 16-bit sensor word -> user-visible Celsius, for a given camera profile/gain. */
class Radiometry(val calibration: Calibration = Calibration(), val environment: Environment = Environment()) {
    fun celsius(profile: CameraDeviceProfile, gain: GainMode, raw: Int): Double =
        calibration.apply(environment.compensate(profile.rawToCelsius(raw, gain)))
}
