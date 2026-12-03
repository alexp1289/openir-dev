package com.openirstudio.core

import kotlin.math.abs

/** Plain-English surface shininess presets that map to an emissivity value. */
enum class SurfaceFinish(val label: String, val emissivity: Double, val subtitle: String) {
    MATTE("Matte", 0.95, "Default · Not shiny (chips, PCB, plastic, rubber, paint, skin)"),
    SEMI_GLOSS("Semi-Gloss", 0.75, "Slight sheen (black heatsinks, cast iron, oily metal)"),
    DULL_METAL("Dull Metal", 0.35, "Bare metal, not mirror-like (brushed steel, dull solder)"),
    SHINY("Shiny / Mirror", 0.10, "Reflective bare metal (fresh solder, bare copper, chrome)");

    /** Short label for tight spaces (top-bar button, spot pill). */
    val short: String get() = if (this == SHINY) "Shiny" else label

    companion object {
        fun match(e: Double): SurfaceFinish? = entries.firstOrNull { abs(it.emissivity - e) < 0.005 }
        /** Short text for [e]: preset short name, or "ε0.45" for a custom value. */
        fun shortLabel(e: Double): String = match(e)?.short ?: "ε" + formatFixed(e, 2)
    }
}
