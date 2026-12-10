package com.openir.core

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Live histogram of the native raw matrix (sensor counts, never the scaled display image).
 *
 * Bins are equally spaced in the **raw** domain, so a bin is one fixed slice of sensor counts whatever the calibration,
 * emissivity or unit; only the tick *labels* depend on those. Everything here is vendor-neutral: dimensions, ranges and the
 * raw -> deg C equation come from the active [CameraDeviceProfile].
 */
object HistogramConfig {
    const val MIN_BINS = 64
    const val MAX_BINS = 128
    private const val DP_PER_BIN = 2f

    /** Bin count for a plot [widthDp] wide (~2 dp per bin), clamped to 64..128 and rounded to 16 so it rarely changes (stable cache key). */
    fun binsFor(widthDp: Float): Int {
        val raw = (widthDp / DP_PER_BIN).toInt()
        return ((raw + 8) / 16 * 16).coerceIn(MIN_BINS, MAX_BINS)
    }
}

/**
 * One finished histogram. Two of these are owned by a [HistogramCache] and reused for the whole session (no per-frame arrays).
 * [counts] holds [bins] valid entries over the inclusive raw domain [lo]..[hi].
 */
class HistogramBuffer {
    val counts = IntArray(HistogramConfig.MAX_BINS)
    var bins = 0; internal set
    var lo = 0; internal set
    var hi = 0; internal set
    var peak = 0; internal set
    var total = 0; internal set
    var cameraId = ""; internal set
    var gain = GainMode.HIGH; internal set
    var serial = -1L; internal set
    var denoiseFrames = 0; internal set

    /** Number of raw values covered, [lo]..[hi] inclusive. */
    val width: Int get() = hi - lo + 1
    val isEmpty: Boolean get() = bins == 0 || total == 0

    /** Bin containing [raw]; values outside the domain clamp to the first / last bin. */
    fun binOf(raw: Int): Int = binIndex(raw, lo, width, bins)

    /** First raw value of bin [i] (0..[bins]); `edgeRaw(bins) == hi + 1`. Bin i holds raw r exactly when edgeRaw(i) <= r < edgeRaw(i+1). */
    fun edgeRaw(i: Int): Int = lo + ((i.toLong() * width + bins - 1) / bins).toInt()

    /** Horizontal position 0..1 of raw boundary [raw] across the plot (not clamped; <0 / >1 means outside the domain). */
    fun fractionOf(raw: Int): Float = (raw - lo).toFloat() / width

    internal fun matches(cameraId: String, gain: GainMode, serial: Long, denoiseFrames: Int, bins: Int, lo: Int, hi: Int) =
        this.serial == serial && this.gain == gain && this.bins == bins && this.lo == lo && this.hi == hi &&
            this.denoiseFrames == denoiseFrames && this.cameraId == cameraId

    internal companion object {
        fun binIndex(raw: Int, lo: Int, width: Int, bins: Int): Int =
            (((raw - lo).toLong() * bins) / width).toInt().coerceIn(0, bins - 1)
    }
}

/** Raw domain the histogram covers: the frame's own min..max, widened to include the colour span so span markers always sit on the plot. */
object HistogramRange {
    fun of(dataMin: Int, dataMax: Int, spanLo: Int, spanHi: Int): IntRange {
        val lo = min(min(dataMin, dataMax), min(spanLo, spanHi))
        val hi = max(max(dataMin, dataMax), max(spanLo, spanHi))
        return lo..max(hi, lo + 1) // never a zero-width domain
    }
}

/**
 * Double-buffered result store. [update] bins [raw] only when the (camera, gain, serial, denoise depth, bin count, range) key changed;
 * the work goes into the buffer that is *not* published, then [current] flips to it, so a reader never sees a half-filled result.
 * Zero allocation per update.
 */
open class HistogramCache {
    private val a = HistogramBuffer()
    private val b = HistogramBuffer()
    @Volatile var current: HistogramBuffer = a; private set
    /** How many times binning actually ran (tests / diagnostics). */
    @Volatile var computations = 0; private set

    open fun update(raw: IntArray, cameraId: String, gain: GainMode, serial: Long, denoiseFrames: Int, bins: Int, lo: Int, hi: Int): HistogramBuffer {
        require(bins in HistogramConfig.MIN_BINS..HistogramConfig.MAX_BINS) { "bins=$bins" }
        require(hi > lo) { "empty domain $lo..$hi" }
        val cur = current
        if (cur.matches(cameraId, gain, serial, denoiseFrames, bins, lo, hi)) return cur
        val back = if (cur === a) b else a
        back.bins = bins; back.lo = lo; back.hi = hi
        back.cameraId = cameraId; back.gain = gain; back.serial = serial; back.denoiseFrames = denoiseFrames
        clearCounts(back.counts, bins)
        val width = hi - lo + 1
        var peak = 0
        for (v in raw) { val i = HistogramBuffer.binIndex(v, lo, width, bins); val c = back.counts[i] + 1; back.counts[i] = c; if (c > peak) peak = c }
        back.peak = peak; back.total = raw.size
        computations++
        current = back
        return back
    }

    /** Forgets everything (camera swap): the next [update] recomputes. */
    fun invalidate() { a.serial = -1; b.serial = -1; a.bins = 0; b.bins = 0; a.total = 0; b.total = 0 }

    private fun clearCounts(arr: IntArray, n: Int) { for (i in 0 until n) arr[i] = 0 }
}

/** Bar height for [count] against the tallest bin [peak]: linear, or logarithmic (`ln(1+n)`) so a few hot pixels stay visible next to a big background. */
object HistogramScale {
    fun fraction(count: Int, peak: Int, log: Boolean): Float {
        if (count <= 0 || peak <= 0) return 0f
        val f = if (log) ln(1.0 + count) / ln(1.0 + peak) else count.toDouble() / peak
        return f.toFloat().coerceIn(0f, 1f)
    }
}

/** Palette colour of each bar: the colour the bin's centre raw value gets in the image (same mapping as `Analyzer.colorize`, inversion included via [lut]). */
object HistogramColors {
    fun fill(buf: HistogramBuffer, spanLo: Int, spanHi: Int, lut: IntArray, out: IntArray) {
        val span = (spanHi - spanLo).coerceAtLeast(1)
        val width = buf.width
        for (i in 0 until buf.bins) {
            val centre = buf.lo + (((2L * i + 1) * width) / (2L * buf.bins)).toInt()
            out[i] = lut[(((centre - spanLo).toLong() * 255) / span).toInt().coerceIn(0, 255)]
        }
    }

    /** Marker outline colour: white behind dark marker colours, black behind light ones (palette ends can be pure black or white). */
    fun contrast(argb: Int): Int {
        val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF
        return if (0.299 * r + 0.587 * g + 0.114 * b < 128) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    }
}

class HistogramTick(val fraction: Float, val raw: Int, val celsius: Double, val label: String)

/** Temperature labels at bin edges. */
object HistogramTicks {
    /** Unit tag shown once on the plot. */
    fun unitLabel(unit: TempUnit): String = unit.symbol

    /**
     * [count] evenly spaced bin edges (first = left edge, last = the highest raw value of the domain).
     * [displayCelsius] is the full pipeline (calibration + emissivity), what the readouts show; [profile] / [gain] supply the factory
     * `rawToCelsius` and `rangeCelsius`: an edge whose factory temperature lies outside the gain's measurable range is not labelled
     * (it would print a meaningless number), but keeps its slot so the others do not shift. Returned in left-to-right order.
     */
    fun compute(buf: HistogramBuffer, count: Int, profile: CameraDeviceProfile, gain: GainMode, displayCelsius: (Int) -> Double, unit: TempUnit, decimals: Int): List<HistogramTick> {
        if (buf.bins == 0 || count < 2) return emptyList()
        val range = profile.rangeCelsius(gain)
        val out = ArrayList<HistogramTick>(count)
        for (k in 0 until count) {
            val edge = (k.toLong() * buf.bins / (count - 1)).toInt()
            val raw = min(buf.edgeRaw(edge), buf.hi)
            if (profile.rawToCelsius(raw, gain) !in range) continue
            val c = displayCelsius(raw)
            // Last tick carries the unit symbol so the plot needs no separate legend.
            out += HistogramTick(edge.toFloat() / buf.bins, raw, c, unit.format(c, decimals, withSymbol = k == count - 1))
        }
        return out
    }
}

enum class HistogramMarkerKind { SPAN_LO, SPAN_HI, ISOTHERM, ALARM_HIGH, ALARM_LOW }

/** [fraction] is clamped to 0..1; [offScale] is -1 / +1 when the real position lies left / right of the plotted domain, else 0. */
class HistogramMarker(val kind: HistogramMarkerKind, val raw: Int, val fraction: Float, val offScale: Int)

/** Raw cut positions for the optional markers; null = that feature is off. Each is the raw boundary the image logic itself uses. */
class HistogramCuts(val spanLo: Int, val spanHi: Int, val isothermCut: Int?, val alarmHighCut: Int?, val alarmLowCut: Int?)

object HistogramMarkers {
    /** Markers for [cuts] on the plot of [buf]. Isotherm uses `Isotherm.cutRaw`; alarms use the same rule as `ThresholdAlarm`. */
    fun compute(buf: HistogramBuffer, cuts: HistogramCuts): List<HistogramMarker> {
        if (buf.bins == 0) return emptyList()
        val out = ArrayList<HistogramMarker>(5)
        fun add(kind: HistogramMarkerKind, raw: Int?) {
            if (raw == null) return
            val f = buf.fractionOf(raw)
            out += HistogramMarker(kind, raw, f.coerceIn(0f, 1f), if (f < 0f) -1 else if (f > 1f) 1 else 0)
        }
        add(HistogramMarkerKind.SPAN_LO, cuts.spanLo)
        add(HistogramMarkerKind.SPAN_HI, cuts.spanHi)
        add(HistogramMarkerKind.ISOTHERM, cuts.isothermCut)
        add(HistogramMarkerKind.ALARM_LOW, cuts.alarmLowCut)
        add(HistogramMarkerKind.ALARM_HIGH, cuts.alarmHighCut)
        return out
    }
}

/**
 * Remembers the last raw cut for a (mode, threshold, radiometry key) so the 17-step search + per-step radiometry runs only when the
 * threshold, mode or calibration / environment actually changed, not every frame.
 */
class CutRawMemo {
    private var mode: IsothermMode? = null
    private var thresholdC = Double.NaN
    private var key: Any? = null
    private var cut = 0

    fun get(mode: IsothermMode, thresholdC: Double, radiometryKey: Any?, celsiusOf: (Int) -> Double): Int {
        if (this.mode == mode && this.thresholdC == thresholdC && this.key == radiometryKey) return cut
        cut = Isotherm.cutRaw(mode, thresholdC, celsiusOf)
        this.mode = mode; this.thresholdC = thresholdC; this.key = radiometryKey
        return cut
    }
}

/** Where the histogram docks inside the HUD's content box (dp). Pure so it can be tested without Compose. */
object HistogramDock {
    class Plan(val widthDp: Float, val heightDp: Float, val bottomPadDp: Float, val endPadDp: Float)

    const val SCALE_BAR_RESERVE_DP = 108f
    private const val MIN_VISIBLE_IMAGE_DP = 160f

    /**
     * Landscape / wide: centred above the bottom bar, ~30% of the width (160..300 dp). Portrait: centred above the shutter row, full width
     * minus the scale bar's rail. Returns null (panel not drawn) when the box is too small to leave the image visible, so it never crowds the HUD.
     */
    fun plan(availWidthDp: Float, availHeightDp: Float, portrait: Boolean, scaleBarShown: Boolean, barHeightDp: Float, shutterBlockDp: Float): Plan? {
        val bottom = if (portrait) barHeightDp + 8f + shutterBlockDp + 6f else barHeightDp + 8f
        val end = if (portrait && scaleBarShown) SCALE_BAR_RESERVE_DP else 0f
        val w = if (portrait) min(availWidthDp - end - 8f, 360f) else (availWidthDp * 0.30f).coerceIn(160f, 300f)
        val h = if (availHeightDp >= 360f) 96f else 76f
        if (w < 160f) return null
        if (availHeightDp - bottom - h < (if (portrait) MIN_VISIBLE_IMAGE_DP + 140f else MIN_VISIBLE_IMAGE_DP)) return null
        return Plan(w, h, bottom, end)
    }
}
