package com.openir.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Which gesture the measurement layer is in while "Spots" is on: spot meters / ROI box (default) or a two-point line profile. */
enum class MeasureTool { SPOT, LINE }

/**
 * The single measuring control shown on the HUD (adjacent Spot / Line buttons, neither lit = off) and in Settings (Off / Spot / Line).
 * It is derived from the saved Spots switch and the live [MeasureTool], so no new setting is stored.
 */
enum class MeasureMode(val label: String) {
    OFF("Off"), SPOT("Spot"), LINE("Line");

    companion object {
        /** The legacy S2 flow ignores the tool, so with [spot2Enabled] a Line tool still reads as Spot. */
        fun of(spotsOn: Boolean, tool: MeasureTool, spot2Enabled: Boolean = false): MeasureMode =
            if (!spotsOn) OFF else if (tool == MeasureTool.LINE && !spot2Enabled) LINE else SPOT

        /** What a tap on the [tapped] HUD button does: the lit button turns measuring off, the other one switches to it. */
        fun afterTap(current: MeasureMode, tapped: MeasureMode): MeasureMode = if (current == tapped) OFF else tapped
    }
}

/**
 * A two-point line probe in normalised displayed-frame space (same space as [SpotSet] / [RoiBox]), so it is independent of the
 * sensor size. Immutable: Compose state holds it directly and every mutator returns a new probe.
 */
class LineProbe(a: NormPoint, b: NormPoint) {
    val a: NormPoint = a.clamped()
    val b: NormPoint = b.clamped()

    fun withA(p: NormPoint) = LineProbe(p, b)
    fun withB(p: NormPoint) = LineProbe(a, p)

    /** The same physical line after the display orientation changes from [old] to [new] (both endpoints are carried along). */
    fun remapped(old: Orientation, new: Orientation): LineProbe {
        if (old == new) return this
        fun m(p: NormPoint) = old.remapNormalized(p.x, p.y, new).let { (x, y) -> NormPoint(x, y) }
        return LineProbe(m(a), m(b))
    }

    /** Sensor-pixel column / row of each endpoint on a [w] x [h] matrix. */
    fun ax(w: Int) = (a.x * w).toInt().coerceIn(0, w - 1)
    fun ay(h: Int) = (a.y * h).toInt().coerceIn(0, h - 1)
    fun bx(w: Int) = (b.x * w).toInt().coerceIn(0, w - 1)
    fun by(h: Int) = (b.y * h).toInt().coerceIn(0, h - 1)

    companion object {
        /**
         * Whether the line (and its readout) is painted: only while Spots is on in the line tool and the legacy S2 flow is off.
         * Saved media additionally requires [MediaExportPlan.overlays]; the interactive view passes `mediaPlan = null`.
         */
        fun visible(line: LineProbe?, showSpots: Boolean, spot2Enabled: Boolean, mediaPlan: MediaExportPlan? = null): Boolean =
            line != null && showSpots && !spot2Enabled && (mediaPlan?.overlays ?: true)
    }
}

/** Plain 2D geometry for hit-testing and cursor projection in view space (pixels). Allocation-free. */
object LineGeometry {
    /** Fraction (0..1) of the foot of the perpendicular from (px, py) on the segment A->B; 0 for a degenerate segment. */
    fun project(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 <= 0f) return 0f
        return (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
    }

    /** Distance from (px, py) to the segment A->B. */
    fun distanceToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val t = project(px, py, ax, ay, bx, by)
        return hypot(px - (ax + (bx - ax) * t), py - (ay + (by - ay) * t))
    }
}

/**
 * Temperatures sampled along a [LineProbe], one value per native sensor pixel step (nearest neighbour on the unscaled matrix:
 * no interpolation, no upscaled image). Buffers are allocated once and reused; [revision] changes on every real re-sample so a
 * plot can redraw only when something changed.
 */
class LineProfile {
    var count = 0; private set
    var celsius = DoubleArray(0); private set
    /** Sensor pixel of each sample (index-aligned with [celsius]). */
    var xs = IntArray(0); private set
    var ys = IntArray(0); private set
    var minC = 0.0; private set
    var maxC = 0.0; private set
    /** Mean of every sample along the line (one sample per native pixel step, so a plain average of the path). */
    var avgC = 0.0; private set
    var minIndex = 0; private set
    var maxIndex = 0; private set
    /** Length of the segment in native pixels (Euclidean; 0 for a single-pixel line). */
    var lengthPx = 0f; private set
    var revision = 0; private set
    val deltaC get() = abs(maxC - minC)

    /** Distance of sample [i] along the line in native pixels. */
    fun distancePx(i: Int): Float = if (count <= 1) 0f else lengthPx * i / (count - 1)
    /** Position of sample [i] along the line, 0..100 %. */
    fun percent(i: Int): Float = if (count <= 1) 0f else 100f * i / (count - 1)
    /** Sample index nearest to [fraction] (0..1) of the way along the line. */
    fun indexAt(fraction: Float): Int = if (count <= 1) 0 else (fraction.coerceIn(0f, 1f) * (count - 1) + 0.5f).toInt()

    /** Exact 0..1 position of sample [i]; the inverse of [indexAt], so a snapped cursor compares equal and never re-writes state. */
    fun fractionOf(i: Int): Float = if (count <= 1) 0f else i.coerceIn(0, count - 1).toFloat() / (count - 1)

    fun minText(unit: TempUnit, decimals: Int) = unit.format(minC, decimals)
    fun maxText(unit: TempUnit, decimals: Int) = unit.format(maxC, decimals)
    fun avgText(unit: TempUnit, decimals: Int) = unit.format(avgC, decimals)
    fun deltaText(unit: TempUnit, decimals: Int) = SpotDelta.format(unit, deltaC, decimals)

    /** Re-samples [probe] on the native [raw] matrix into the reused buffers (nearest neighbour, one value per pixel step). */
    fun fill(raw: IntArray, w: Int, h: Int, probe: LineProbe, celsius: (Int) -> Double) {
        val x0 = probe.ax(w); val y0 = probe.ay(h); val x1 = probe.bx(w); val y1 = probe.by(h)
        val dx = x1 - x0; val dy = y1 - y0
        val n = sampleCount(x0, y0, x1, y1)
        if (this.celsius.size < n) { this.celsius = DoubleArray(n); xs = IntArray(n); ys = IntArray(n) }
        var mn = Double.POSITIVE_INFINITY; var mx = Double.NEGATIVE_INFINITY; var mnI = 0; var mxI = 0; var sum = 0.0
        val steps = n - 1
        for (i in 0 until n) {
            val t = if (steps == 0) 0f else i.toFloat() / steps
            val x = (x0 + dx * t + 0.5f).toInt().coerceIn(0, w - 1)
            val y = (y0 + dy * t + 0.5f).toInt().coerceIn(0, h - 1)
            val c = celsius(raw[y * w + x])
            xs[i] = x; ys[i] = y; this.celsius[i] = c
            sum += c
            if (c < mn) { mn = c; mnI = i }
            if (c > mx) { mx = c; mxI = i }
        }
        count = n; minC = mn; maxC = mx; avgC = sum / n; minIndex = mnI; maxIndex = mxI
        lengthPx = hypot(dx.toFloat(), dy.toFloat())
        revision++
    }

    companion object {
        /** One sample per native pixel step along the longer axis, inclusive of both end pixels (always >= 1). */
        fun sampleCount(x0: Int, y0: Int, x1: Int, y1: Int): Int = max(abs(x1 - x0), abs(y1 - y0)) + 1
    }
}

/**
 * Memoises the one [LineProfile] so a redraw on the same frame, or a drag that stays on the same pixels, never re-samples.
 * Valid while the frame's [raw] array (identity), the matrix size, both end pixels and [radiometryKey] (calibration, environment,
 * gain, camera: anything that changes raw -> Celsius) are unchanged. The returned profile and its arrays are reused in place.
 */
class LineProfileCache {
    private val profile = LineProfile()
    private var valid = false
    private var raw: IntArray? = null
    private var width = 0; private var height = 0
    private var x0 = -1; private var y0 = -1; private var x1 = -1; private var y1 = -1
    private var key: Any? = null
    /** Number of real re-samples performed (for tests and diagnostics). */
    var samples = 0; private set
    /** Number of [get] calls; `lookups - samples` is how many were served from the memo. */
    var lookups = 0; private set

    fun get(raw: IntArray, width: Int, height: Int, probe: LineProbe, radiometryKey: Any?, celsius: (Int) -> Double): LineProfile {
        lookups++
        val ax = probe.ax(width); val ay = probe.ay(height); val bx = probe.bx(width); val by = probe.by(height)
        if (valid && raw === this.raw && width == this.width && height == this.height &&
            ax == x0 && ay == y0 && bx == x1 && by == y1 && radiometryKey == key) return profile
        profile.fill(raw, width, height, probe, celsius)
        samples++
        this.raw = raw; this.width = width; this.height = height
        x0 = ax; y0 = ay; x1 = bx; y1 = by; key = radiometryKey; valid = true
        return profile
    }

    /** Drops the memo (camera swap / line removed); the buffers are kept for the next line. */
    fun clear() { valid = false; raw = null; key = null }
}

/** Where the line plot panel docks, as pure dp maths (no Compose) so it can be unit-tested for clipping. */
object LinePlotDock {
    class Plan(val widthDp: Float, val heightDp: Float, val bottomPadDp: Float, val endPadDp: Float)

    private const val MIN_VISIBLE_IMAGE_DP = 160f

    /**
     * Landscape: bottom-start above the bottom bar (~30% width, 180..320 dp), stacked above the histogram only when both would collide.
     * Portrait: above the shutter row, full width minus the scale bar rail. [histogramHeightDp] is the histogram panel's height when it is shown (else null).
     * Returns null (panel hidden) when the image would no longer be visible.
     */
    fun plan(availWidthDp: Float, availHeightDp: Float, portrait: Boolean, scaleBarShown: Boolean, barHeightDp: Float, shutterBlockDp: Float, histogramHeightDp: Float?): Plan? {
        val base = if (portrait) barHeightDp + 8f + shutterBlockDp + 6f else barHeightDp + 8f
        val end = if (portrait && scaleBarShown) HistogramDock.SCALE_BAR_RESERVE_DP else 0f
        val w = if (portrait) minOf(availWidthDp - end - 8f, 360f) else (availWidthDp * 0.30f).coerceIn(180f, 320f)
        val h = if (availHeightDp >= 360f) 110f else 88f
        if (w < 160f) return null
        // Landscape: the histogram is centred, so the plot only stacks when the two columns would overlap.
        val stack = histogramHeightDp != null && (portrait || availWidthDp < 2f * w + (availWidthDp * 0.30f).coerceIn(160f, 300f))
        val bottom = if (stack) base + (histogramHeightDp ?: 0f) + 6f else base
        if (availHeightDp - bottom - h < (if (portrait) MIN_VISIBLE_IMAGE_DP + 140f else MIN_VISIBLE_IMAGE_DP)) return null
        return Plan(w, h, bottom, end)
    }
}
