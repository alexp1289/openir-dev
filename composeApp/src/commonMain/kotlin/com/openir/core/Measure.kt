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

    /** Moves spot [index] to [p]; returns this set when nothing changes so a no-op drag delta never invalidates state. */
    fun move(index: Int, p: NormPoint): SpotSet {
        if (index !in points.indices) return this
        val c = p.clamped()
        if (points[index] == c) return this
        return SpotSet(points.toMutableList().also { it[index] = c })
    }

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

/**
 * Memoises the last [RoiStats] so a drag that keeps the same pixel bounds on the same frame never re-scans the matrix.
 * Valid while the frame's [raw] array (identity), the matrix size, the covered pixel bounds and [radiometryKey]
 * (anything that changes the raw -> Celsius mapping: calibration, environment, gain) are unchanged.
 */
class RoiStatsCache {
    private var raw: IntArray? = null
    private var width = 0; private var height = 0
    private var x0 = -1; private var y0 = -1; private var x1 = -1; private var y1 = -1
    private var key: Any? = null
    private var stats: RoiStats? = null
    /** Number of real matrix scans performed (for tests and diagnostics). */
    var scans = 0; private set

    fun measure(raw: IntArray, width: Int, height: Int, box: RoiBox, radiometryKey: Any?, celsius: (Int) -> Double): RoiStats {
        val b = box.pixelBounds(width, height)
        val hit = stats
        if (hit != null && raw === this.raw && width == this.width && height == this.height &&
            b[0] == x0 && b[1] == y0 && b[2] == x1 && b[3] == y1 && radiometryKey == key) return hit
        val st = RoiStats.measure(raw, width, height, box, celsius)
        scans++
        this.raw = raw; this.width = width; this.height = height
        x0 = b[0]; y0 = b[1]; x1 = b[2]; y1 = b[3]; key = radiometryKey; stats = st
        return st
    }

    fun clear() { raw = null; stats = null; key = null }
}

/** Top-left of a spot's temperature pill, in view pixels. */
class LabelPos(val x: Float, val y: Float)

/**
 * Places a [bw] x [bh] pill for a crosshair at ([px], [py]) inside the thermal viewport [left]..[right] x [top]..[bottom].
 * Default: beside the crosshair (right, else left), vertically centred. When that would clip the top edge the pill flips
 * below the crosshair and is centred horizontally (shifted to stay inside the viewport near the left/right edges).
 * [offset] is the crosshair-centre to pill gap; [right] is the usable right bound (excludes any scale bar).
 */
fun placeSpotLabel(px: Float, py: Float, bw: Float, bh: Float, offset: Float, left: Float, top: Float, right: Float, bottom: Float): LabelPos {
    val maxX = (right - bw).coerceAtLeast(left); val maxY = (bottom - bh).coerceAtLeast(top)
    if (py - bh / 2f < top) {
        return LabelPos((px - bw / 2f).coerceIn(left, maxX), (py + offset).coerceIn(top, maxY))
    }
    var x = px + offset
    if (x + bw > right) x = px - offset - bw
    return LabelPos(x.coerceIn(left, maxX), (py - bh / 2f).coerceIn(top, maxY))
}
