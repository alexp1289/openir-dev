package com.openir.diag

/** Scalar summary of one frame: raw counts and factory deg C. Aggregates only, never pixels. */
internal class FrameAggregate(val rawMin: Int, val rawMax: Int, val rawMean: Double, val cMin: Float, val cMax: Float, val cMean: Double) {
    companion object {
        fun of(raw: IntArray, celsius: FloatArray): FrameAggregate? {
            if (raw.isEmpty() || celsius.size != raw.size) return null
            var rLo = Int.MAX_VALUE; var rHi = Int.MIN_VALUE; var rSum = 0L
            for (v in raw) { if (v < rLo) rLo = v; if (v > rHi) rHi = v; rSum += v }
            var cLo = Float.POSITIVE_INFINITY; var cHi = Float.NEGATIVE_INFINITY; var cSum = 0.0
            for (v in celsius) { if (v < cLo) cLo = v; if (v > cHi) cHi = v; cSum += v }
            return FrameAggregate(rLo, rHi, rSum.toDouble() / raw.size, cLo, cHi, cSum / celsius.size)
        }
    }
}

/**
 * Read-only per-step statistics for the Diagnostic HUD's gain sequence (High -> Low -> High, 30 s each). Frames recorded with a gain other
 * than the step's own (the frames around a switch) are counted but excluded. Holds only a running aggregate plus the last [settleWindowMs]
 * of per-frame means; the one-line [summary] carries no pixel data.
 */
internal class GainStepStats(
    val stepNumber: Int, val gainLabel: String, private val gainName: String, val startedAtMs: Long,
    val subjectNumber: Int, private val fps: Int = 0, private val durationMs: Long = DURATION_MS, private val settleWindowMs: Long = SETTLE_WINDOW_MS,
) {
    private var frames = 0
    private var otherGain = 0
    private var rawMin = Int.MAX_VALUE; private var rawMax = Int.MIN_VALUE; private var rawMeanSum = 0.0
    private var cMin = Float.POSITIVE_INFINITY; private var cMax = Float.NEGATIVE_INFINITY; private var cMeanSum = 0.0
    private class Sample(val t: Long, val rawMean: Double, val cMean: Double)
    private val tail = ArrayDeque<Sample>()
    var lastSerial: Long? = null; private set
    /** True once a frame past the step's duration (or [finish] with the full duration elapsed) closed the step. */
    var closed = false; private set

    /** Adds one frame; returns true when this frame is past the duration and the step should be finished as complete. */
    fun add(nowMs: Long, serial: Long, frameGain: String, agg: FrameAggregate): Boolean {
        if (closed) return false
        if (nowMs - startedAtMs >= durationMs) return true
        if (frameGain != gainName) { otherGain++; return false }
        frames++; lastSerial = serial
        if (agg.rawMin < rawMin) rawMin = agg.rawMin
        if (agg.rawMax > rawMax) rawMax = agg.rawMax
        if (agg.cMin < cMin) cMin = agg.cMin
        if (agg.cMax > cMax) cMax = agg.cMax
        rawMeanSum += agg.rawMean; cMeanSum += agg.cMean
        tail.addLast(Sample(nowMs, agg.rawMean, agg.cMean))
        while (tail.isNotEmpty() && nowMs - tail.first().t > settleWindowMs) tail.removeFirst()
        return false
    }

    /** One log line for the step; null when already closed. [endMs] is when the step ended (30 s, an early gain switch, or subject end). */
    fun finish(endMs: Long): String? {
        if (closed) return null
        closed = true
        val elapsed = (endMs - startedAtMs).coerceIn(0, Long.MAX_VALUE)
        val complete = elapsed >= durationMs
        val head = "Gain step #$stepNumber $gainLabel " + (if (complete) "complete (${secs(durationMs)} s)" else "ended early after ${secs(elapsed)} s") + " [Subject #$subjectNumber]"
        val expected = if (fps > 0) elapsed * fps / 1000 else 0L
        // Samples are INCOMPLETE when under 90% of the native-rate frames expected for the elapsed time arrived at this gain (stalls, NUC holds, switch lag).
        val samples = if (expected <= 0) "" else if (frames < expected * 9 / 10) " samples=INCOMPLETE($frames of ~$expected expected)" else " samples=OK($frames of ~$expected expected)"
        if (frames == 0) return "$head: no frames at this gain (otherGainFrames=$otherGain)$samples"
        val n = tail.size
        val settled = if (n == 0) "settled: none"
            else "settled(last ${secs(settleWindowMs)} s, frames=$n) rawMean=${f(tail.sumOf { it.rawMean } / n, 1)} C mean=${f(tail.sumOf { it.cMean } / n, 2)}"
        return "$head: frames=$frames otherGainFrames=$otherGain$samples raw[min=$rawMin mean=${f(rawMeanSum / frames, 1)} max=$rawMax] " +
            "C[min=${f(cMin.toDouble(), 2)} mean=${f(cMeanSum / frames, 2)} max=${f(cMax.toDouble(), 2)}] $settled (factory C, aggregates only)"
    }

    private fun secs(ms: Long) = f(ms / 1000.0, 1)
    private fun f(v: Double, d: Int): String {
        var scale = 1L; repeat(d) { scale *= 10 }
        val r = kotlin.math.round(v * scale).toLong()
        val a = kotlin.math.abs(r)
        return (if (r < 0) "-" else "") + (a / scale) + "." + (a % scale).toString().padStart(d, '0')
    }

    companion object {
        const val DURATION_MS = 30_000L
        const val SETTLE_WINDOW_MS = 5_000L
    }
}
