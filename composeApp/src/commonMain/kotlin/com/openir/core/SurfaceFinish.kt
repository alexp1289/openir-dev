package com.openir.core

import kotlin.math.abs

/** One-tap surface presets that map to an emissivity value. "Custom" is any other value (see [match] == null). */
enum class SurfaceFinish(val label: String, val emissivity: Double, val subtitle: String, val short: String) {
    MATTE("Matte / Skin", 0.95, "Default · Not shiny (skin, plastic, rubber, paint, tape)", "Matte"),
    PCB("PCB / Solder Mask", 0.90, "Green or black board coating, chips", "PCB"),
    OXIDIZED_METAL("Oxidized Metal", 0.60, "Dull, rusty or anodised metal", "Oxidized"),
    SHINY_METAL("Shiny Metal", 0.15, "Reflective bare metal (fresh solder, bare copper, chrome)", "Shiny");

    companion object {
        /** The four one-tap presets as (label, emissivity); the single source for both the Surface picker and the Calibration screen. */
        val presets: List<Pair<String, Double>> get() = entries.map { it.label to it.emissivity }
        fun match(e: Double): SurfaceFinish? = entries.firstOrNull { abs(it.emissivity - e) < 0.005 }
        /** A value near [e] that is not a preset, used when the user taps "Custom" while a preset is active. */
        fun customSeed(e: Double): Double {
            for (d in listOf(-0.01, 0.01, -0.02, 0.02)) { val v = kotlin.math.round((e + d) * 100) / 100.0; if (v in 0.01..1.0 && match(v) == null) return v }
            return e
        }
        /** Short text for [e]: preset short name, or "ε0.45" for a custom value. */
        fun shortLabel(e: Double): String = match(e)?.short ?: "ε" + formatFixed(e, 2)
    }
}
