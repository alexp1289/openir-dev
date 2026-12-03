package com.openirstudio.core

/** 256-entry packed-ARGB lookup tables for false-colour rendering. */
enum class Palette(val label: String, private val stops: List<Pair<Double, Int>>, private val gamma: Double = 1.0) {
    IRONBOW("Ironbow", listOf(0.0 to 0x000000, 0.14 to 0x20008A, 0.33 to 0x9B0A8C, 0.52 to 0xE03C28, 0.72 to 0xFFA000, 0.9 to 0xFFEC50, 1.0 to 0xFFFFFF)),
    WHITE_HOT("White Hot", listOf(0.0 to 0x000000, 1.0 to 0xFFFFFF)),
    BLACK_HOT("Black Hot", listOf(0.0 to 0xFFFFFF, 1.0 to 0x000000)),
    LAVA("Lava / Red Hot", listOf(0.0 to 0x000000, 0.25 to 0x5A0000, 0.5 to 0xD01000, 0.75 to 0xFF8C00, 0.9 to 0xFFE040, 1.0 to 0xFFFFFF)),
    RAINBOW("Rainbow", listOf(0.0 to 0x000080, 0.2 to 0x0040FF, 0.4 to 0x00E0E0, 0.6 to 0x40E040, 0.8 to 0xFFE000, 1.0 to 0xFF1000)),
    INFERNO("Inferno", listOf(0.0 to 0x000004, 0.125 to 0x1F0C48, 0.25 to 0x550F6D, 0.375 to 0x88226A, 0.5 to 0xBA3655, 0.625 to 0xE35933, 0.75 to 0xF98C0A, 0.875 to 0xF9C932, 1.0 to 0xFCFFA4)),
    VIRIDIS("Viridis", listOf(0.0 to 0x440154, 0.125 to 0x472C7A, 0.25 to 0x3B518B, 0.375 to 0x2C718E, 0.5 to 0x21908D, 0.625 to 0x27AD81, 0.75 to 0x5CC863, 0.875 to 0xAADC32, 1.0 to 0xFDE725)),
    ARCTIC("Arctic", listOf(0.0 to 0x00001E, 0.3 to 0x0A3C96, 0.55 to 0x00A8D8, 0.8 to 0xB4F0FF, 1.0 to 0xFFFFFF)),
    GRAYSCALE("Grayscale", listOf(0.0 to 0x000000, 1.0 to 0xFFFFFF), gamma = 2.2);

    private val lut: IntArray by lazy { build(false) }
    private val lutInverted: IntArray by lazy { build(true) }

    /** Packed ARGB table with 256 entries. */
    fun table(inverted: Boolean): IntArray = if (inverted) lutInverted else lut

    /** ARGB for a 0..1 position (used by swatches and the scale bar). */
    fun colorAt(t: Double, inverted: Boolean): Int = table(inverted)[(t.coerceIn(0.0, 1.0) * 255).toInt()]

    private fun build(inverted: Boolean): IntArray = IntArray(256) { i ->
        var t = (if (inverted) 255 - i else i) / 255.0
        if (gamma != 1.0) t = powD(t, 1.0 / gamma)
        interpolate(t)
    }

    private fun interpolate(t: Double): Int {
        var k = 1
        while (k < stops.lastIndex && t > stops[k].first) k++
        val (p0, c0) = stops[k - 1]; val (p1, c1) = stops[k]
        val f = if (p1 == p0) 0.0 else ((t - p0) / (p1 - p0)).coerceIn(0.0, 1.0)
        fun ch(shift: Int): Int {
            val a = (c0 shr shift) and 0xFF; val b = (c1 shr shift) and 0xFF
            return (a + (b - a) * f).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    companion object {
        fun fromName(name: String?) = entries.firstOrNull { it.name == name } ?: IRONBOW
    }
}

private fun powD(x: Double, y: Double) = kotlin.math.exp(y * kotlin.math.ln(x.coerceAtLeast(1e-9)))
