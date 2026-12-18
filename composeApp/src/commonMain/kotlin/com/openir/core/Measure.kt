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
 * Every mutator returns a new set; positions are clamped into the frame. Each spot carries a stable 1-based id
 * (shown as `P1`..`P5`): a new spot takes the lowest free id and removing one never renumbers the others.
 */
class SpotSet private constructor(val points: List<NormPoint>, private val ids: IntArray) {
    constructor() : this(emptyList(), IntArray(0))

    val size get() = points.size
    val isEmpty get() = points.isEmpty()
    val isFull get() = points.size >= MAX

    /** Stable id (1..[MAX]) of the spot at [index]. */
    fun idAt(index: Int): Int = ids[index]

    /** Preallocated `P<id>` label of the spot at [index] (no per-frame string building). */
    fun labelAt(index: Int): String = LABELS[ids[index] - 1]

    /** Adds a spot at [p] (clamped) with the lowest unused id; returns this set unchanged when already full. */
    fun add(p: NormPoint): SpotSet {
        if (isFull) return this
        var id = 1
        while (ids.contains(id)) id++
        return SpotSet(points + p.clamped(), ids + id)
    }

    /** Moves spot [index] to [p]; returns this set when nothing changes so a no-op drag delta never invalidates state. */
    fun move(index: Int, p: NormPoint): SpotSet {
        if (index !in points.indices) return this
        val c = p.clamped()
        if (points[index] == c) return this
        return SpotSet(points.toMutableList().also { it[index] = c }, ids) // ids are never mutated, so sharing is safe
    }

    fun removeAt(index: Int): SpotSet =
        if (index !in points.indices) this
        else SpotSet(points.filterIndexed { i, _ -> i != index }, IntArray(ids.size - 1) { ids[if (it < index) it else it + 1] })

    /** Index of the spot nearest to [p] within [maxDist] (same units as the coordinates), or -1. */
    fun nearest(p: NormPoint, maxDist: Float): Int {
        var best = -1; var bestD = maxDist
        points.forEachIndexed { i, q -> val d = hypot(q.x - p.x, q.y - p.y); if (d <= bestD) { bestD = d; best = i } }
        return best
    }

    companion object {
        const val MAX = 5
        private val LABELS = Array(MAX) { "P${it + 1}" }
    }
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

        /** Same scan as above through a prebuilt [lut]: one table read per pixel, identical results. */
        fun measure(raw: IntArray, width: Int, height: Int, box: RoiBox, lut: RawCelsiusLut): RoiStats {
            val b = box.pixelBounds(width, height)
            var mn = Double.POSITIVE_INFINITY; var mx = Double.NEGATIVE_INFINITY; var sum = 0.0; var n = 0
            for (y in b[1]..b[3]) {
                var i = y * width + b[0]
                for (x in b[0]..b[2]) {
                    val c = lut.celsius(raw[i++])
                    if (c < mn) mn = c
                    if (c > mx) mx = c
                    sum += c; n++
                }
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
    private var epoch = Long.MIN_VALUE
    private var stats: RoiStats? = null
    /** Number of real matrix scans performed (for tests and diagnostics). */
    var scans = 0; private set
    /** Calls answered from the memo without scanning. */
    var hits = 0L; private set
    /** How long each real scan took (written by the thread that draws, the UI thread). */
    val scanTimes = DurationWindow()

    fun measure(raw: IntArray, width: Int, height: Int, box: RoiBox, radiometryKey: Any?, celsius: (Int) -> Double): RoiStats =
        memo(raw, width, height, box, radiometryKey, 0L) { RoiStats.measure(raw, width, height, box, celsius) }

    /**
     * [measure] through a prebuilt [lut]. [epoch] (a [MeasurementEpoch] value) is part of the key, so a result from before a camera swap,
     * rotation, or playback change can never be served after it.
     */
    fun measure(raw: IntArray, width: Int, height: Int, box: RoiBox, radiometryKey: Any?, lut: RawCelsiusLut, epoch: Long = 0L): RoiStats =
        memo(raw, width, height, box, radiometryKey, epoch) { RoiStats.measure(raw, width, height, box, lut) }

    private inline fun memo(raw: IntArray, width: Int, height: Int, box: RoiBox, radiometryKey: Any?, epoch: Long, scan: () -> RoiStats): RoiStats {
        val b = box.pixelBounds(width, height)
        val hit = stats
        if (hit != null && raw === this.raw && width == this.width && height == this.height &&
            b[0] == x0 && b[1] == y0 && b[2] == x1 && b[3] == y1 && radiometryKey == key && epoch == this.epoch) { hits++; return hit }
        val st = scanTimes.time(scan)
        scans++
        this.raw = raw; this.width = width; this.height = height
        x0 = b[0]; y0 = b[1]; x1 = b[2]; y1 = b[3]; key = radiometryKey; this.epoch = epoch; stats = st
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

/**
 * Keeps spot temperature pills from stacking on top of each other. Reuse one instance per view: [reset] at the start of a frame,
 * then [place] each pill in order; the chosen top-left is read from [x] / [y]. Preallocated, so a 25 Hz redraw allocates nothing.
 * Each pill tries its default slot first (the one [placeSpotLabel] picks), then right, left, below and above the crosshair, and
 * keeps the first slot that is clear of the pills already placed (falling back to the default when every slot collides).
 */
class SpotLabelPlacer(private val capacity: Int = SpotSet.MAX + 3) {
    private val rects = FloatArray(capacity * 4) // x, y, w, h per placed pill
    private var n = 0
    var x = 0f; private set
    var y = 0f; private set

    fun reset() { n = 0 }

    fun place(px: Float, py: Float, bw: Float, bh: Float, offset: Float, left: Float, top: Float, right: Float, bottom: Float) {
        val maxX = (right - bw).coerceAtLeast(left); val maxY = (bottom - bh).coerceAtLeast(top)
        var defX = 0f; var defY = 0f
        for (k in 0..4) {
            var cx: Float; var cy: Float
            when (k) {
                0 -> if (py - bh / 2f < top) { cx = px - bw / 2f; cy = py + offset }
                     else { cx = px + offset; if (cx + bw > right) cx = px - offset - bw; cy = py - bh / 2f }
                1 -> { cx = px + offset; cy = py - bh / 2f }
                2 -> { cx = px - offset - bw; cy = py - bh / 2f }
                3 -> { cx = px - bw / 2f; cy = py + offset }
                else -> { cx = px - bw / 2f; cy = py - offset - bh }
            }
            cx = cx.coerceIn(left, maxX); cy = cy.coerceIn(top, maxY)
            if (k == 0) { defX = cx; defY = cy }
            if (isClear(cx, cy, bw, bh)) { commit(cx, cy, bw, bh); return }
        }
        commit(defX, defY, bw, bh)
    }

    private fun isClear(cx: Float, cy: Float, bw: Float, bh: Float): Boolean {
        for (i in 0 until n) {
            val o = i * 4
            if (cx < rects[o] + rects[o + 2] && cx + bw > rects[o] && cy < rects[o + 1] + rects[o + 3] && cy + bh > rects[o + 1]) return false
        }
        return true
    }

    private fun commit(cx: Float, cy: Float, bw: Float, bh: Float) {
        x = cx; y = cy
        if (n < capacity) { val o = n * 4; rects[o] = cx; rects[o + 1] = cy; rects[o + 2] = bw; rects[o + 3] = bh; n++ }
    }
}
