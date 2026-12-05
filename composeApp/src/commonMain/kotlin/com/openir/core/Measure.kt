package com.openir.core

import kotlin.math.abs
import kotlin.math.hypot

/** A point in normalised (0..1) displayed-frame space; independent of the active sensor's pixel size. */
data class NormPoint(val x: Float, val y: Float) {
    /** This point clamped into the frame. */
    fun clamped() = NormPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

    /** Sensor pixel under this point on a [width] x [height] matrix (always inside the matrix). */
    fun pixel(width: Int, height: Int): Pair<Int, Int> =
        (x * width).toInt().coerceIn(0, width - 1) to (y * height).toInt().coerceIn(0, height - 1)
}

/**
 * The movable spot meters: at most [MAX] points, immutable so Compose state can hold it directly.
 * Every mutator returns a new set; positions are clamped into the frame.
 */
class SpotSet private constructor(val points: List<NormPoint>) {
    constructor() : this(emptyList())

    val size get() = points.size
    val isEmpty get() = points.isEmpty()
    val isFull get() = points.size >= MAX

    /** Adds a spot at [p] (clamped); returns this set unchanged when already full. */
    fun add(p: NormPoint): SpotSet = if (isFull) this else SpotSet(points + p.clamped())

    fun move(index: Int, p: NormPoint): SpotSet =
        if (index !in points.indices) this else SpotSet(points.toMutableList().also { it[index] = p.clamped() })

    fun removeAt(index: Int): SpotSet =
        if (index !in points.indices) this else SpotSet(points.filterIndexed { i, _ -> i != index })

    /** Index of the spot nearest to [p] within [maxDist] (same units as the coordinates), or -1. */
    fun nearest(p: NormPoint, maxDist: Float): Int {
        var best = -1; var bestD = maxDist
        points.forEachIndexed { i, q -> val d = hypot(q.x - p.x, q.y - p.y); if (d <= bestD) { bestD = d; best = i } }
        return best
    }

    companion object { const val MAX = 5 }
}

/** A dragged region of interest in normalised space, stored with ordered corners. */
class RoiBox(a: NormPoint, b: NormPoint) {
    val left: Float; val top: Float; val right: Float; val bottom: Float
    init {
        val p = a.clamped(); val q = b.clamped()
        left = minOf(p.x, q.x); right = maxOf(p.x, q.x); top = minOf(p.y, q.y); bottom = maxOf(p.y, q.y)
    }

    /** Inclusive sensor-pixel bounds (x0, y0, x1, y1) covering the box; at least one pixel, always inside the matrix. */
    fun pixelBounds(width: Int, height: Int): IntArray {
        val x0 = (left * width).toInt().coerceIn(0, width - 1)
        val y0 = (top * height).toInt().coerceIn(0, height - 1)
        val x1 = (right * width).toInt().coerceIn(x0, width - 1)
        val y1 = (bottom * height).toInt().coerceIn(y0, height - 1)
        return intArrayOf(x0, y0, x1, y1)
    }
}

/** Region statistics in Celsius; [delta] = max - min is a temperature *difference*. Use [format] for the active unit. */
class RoiStats(val minC: Double, val maxC: Double, val avgC: Double, val pixels: Int) {
    val deltaC get() = abs(maxC - minC)

    fun minText(unit: TempUnit, decimals: Int) = unit.format(minC, decimals)
    fun maxText(unit: TempUnit, decimals: Int) = unit.format(maxC, decimals)
    fun avgText(unit: TempUnit, decimals: Int) = unit.format(avgC, decimals)
    fun deltaText(unit: TempUnit, decimals: Int) = SpotDelta.format(unit, deltaC, decimals)

    companion object {
        /** Measures [box] on the unscaled native [raw] matrix; each pixel goes through [celsius] (full radiometry). */
        fun measure(raw: IntArray, width: Int, height: Int, box: RoiBox, celsius: (Int) -> Double): RoiStats {
            val b = box.pixelBounds(width, height)
            var mn = Double.POSITIVE_INFINITY; var mx = Double.NEGATIVE_INFINITY; var sum = 0.0; var n = 0
            for (y in b[1]..b[3]) for (x in b[0]..b[2]) {
                val c = celsius(raw[y * width + x])
                if (c < mn) mn = c
                if (c > mx) mx = c
                sum += c; n++
            }
            return RoiStats(mn, mx, sum / n, n)
        }
    }
}
