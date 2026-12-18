package com.openir.diag

/** Scalar summary of one frame: raw counts and factory deg C. Aggregates only, never pixels. */
internal class FrameAggregate(val rawMin: Int, val rawMax: Int, val rawMean: Double, val cMin: Float, val cMax: Float, val cMean: Double, val checksum: Int = 0) {
    /** True when every scalar (including the 32-bit content checksum) matches [o]: the camera re-delivered the previous frame. Never stores pixels. */
    fun sameAs(o: FrameAggregate) = rawMin == o.rawMin && rawMax == o.rawMax && rawMean == o.rawMean && cMean == o.cMean && checksum == o.checksum

    companion object {
        fun of(raw: IntArray, celsius: FloatArray): FrameAggregate? {
            if (raw.isEmpty() || celsius.size != raw.size) return null
            var rLo = Int.MAX_VALUE; var rHi = Int.MIN_VALUE; var rSum = 0L; var h = 17
            for (v in raw) { if (v < rLo) rLo = v; if (v > rHi) rHi = v; rSum += v; h = h * 31 + v }
            var cLo = Float.POSITIVE_INFINITY; var cHi = Float.NEGATIVE_INFINITY; var cSum = 0.0
            for (v in celsius) { if (v < cLo) cLo = v; if (v > cHi) cHi = v; cSum += v }
            return FrameAggregate(rLo, rHi, rSum.toDouble() / raw.size, cLo, cHi, cSum / celsius.size, h)
        }
    }
}

/**
 * Flags frames the camera re-delivered unchanged (the repeats during a shutter cycle or a gain-switch freeze) by comparing each frame's
 * scalar aggregate with the previous one. Holds one aggregate only; never pixels. Vendor-neutral: no camera model or protocol knowledge.
 */
internal class RepeatedFrameDetector {
    private var previous: FrameAggregate? = null
    /** True when [agg] is identical to the frame seen just before it. Call once per delivered frame, in order. */
    fun isRepeat(agg: FrameAggregate): Boolean { val p = previous; previous = agg; return p != null && agg.sameAs(p) }
    fun reset() { previous = null }
}

/**
 * Read-only per-step statistics for the Diagnostic HUD's gain sequence (High -> Low -> High -> Low, 90 s each). Frames recorded with a gain other
 * than the step's own (the frames around a switch) are counted but excluded. Holds only a running aggregate plus the last [settleWindowMs]
 * of per-frame means; the one-line [summary] carries no pixel data.
 */
internal class GainStepStats(
    val stepNumber: Int, val gainLabel: String, private val gainName: String, val startedAtMs: Long,
    val subjectNumber: Int, private val fps: Int = 0, private val durationMs: Long = DURATION_MS, private val settleWindowMs: Long = SETTLE_WINDOW_MS,
    private val driftSkipMs: Long = DRIFT_SKIP_MS,
    private val simulated: Boolean = false,
) {
    private var frames = 0
    private var otherGain = 0
    private var nucFrames = 0
    private var welfordMean = 0.0; private var welfordM2 = 0.0
    private var headSum = 0.0; private var headN = 0
    /** Settled outcome, available after [finish]. */
    var result: GainStepResult? = null; private set
    private var rawMin = Int.MAX_VALUE; private var rawMax = Int.MIN_VALUE; private var rawMeanSum = 0.0
    private var cMin = Float.POSITIVE_INFINITY; private var cMax = Float.NEGATIVE_INFINITY; private var cMeanSum = 0.0
    private class Sample(val t: Long, val rawMean: Double, val cMean: Double)
    private val tail = ArrayDeque<Sample>()
    // 10 s trajectory: per-window sum / count of the measured per-frame mean (scalars only).
    private val windowCount = ((durationMs + TRAJECTORY_WINDOW_MS - 1) / TRAJECTORY_WINDOW_MS).toInt().coerceAtLeast(1)
    private val windowSum = DoubleArray(windowCount); private val windowN = IntArray(windowCount)
    // Shutter-event jump: mean just before a run of held/repeated frames vs the first genuine frame after it.
    private class Jump(val atMs: Long, val held: Int, val dC: Double, val dRaw: Double)
    private val jumps = ArrayList<Jump>(); private var jumpCount = 0
    private var heldRun = 0; private var heldStartMs = 0L; private var preC: Double? = null; private var preRaw = 0.0
    var lastSerial: Long? = null; private set
    // Serial accounting over every frame offered to this step (before the gain / NUC filters); read-only, never affects the statistics.
    private var firstOffered: Long? = null; private var lastOffered: Long? = null
    private var offered = 0; private var serialsIncreasing = true
    /** True once a frame past the step's duration (or [finish] with the full duration elapsed) closed the step. */
    var closed = false; private set

    /** Adds one frame; returns true when this frame is past the duration and the step should be finished as complete. */
    fun add(nowMs: Long, serial: Long, frameGain: String, agg: FrameAggregate, nucActive: Boolean = false, repeatedFrame: Boolean = false): Boolean {
        if (closed) return false
        if (nowMs - startedAtMs >= durationMs) return true
        offered++
        if (firstOffered == null) firstOffered = serial
        else if (serial <= (lastOffered ?: serial)) serialsIncreasing = false
        lastOffered = serial
        if (frameGain != gainName) { otherGain++; return false }
        // Shutter-cycle frames are held / partial / re-delivered duplicates: counted, not measured.
        if (nucActive || repeatedFrame) {
            nucFrames++
            if (heldRun == 0) { // a held run starts: remember the mean of the last ~1 s of genuine frames just before it
                heldStartMs = nowMs
                val pre = tail.filter { nowMs - it.t <= PRE_WINDOW_MS }.takeLast(PRE_FRAMES)
                preC = if (pre.isEmpty()) null else pre.sumOf { it.cMean } / pre.size
                preRaw = if (pre.isEmpty()) 0.0 else pre.sumOf { it.rawMean } / pre.size
            }
            heldRun++
            return false
        }
        if (heldRun > 0) { // first genuine frame after the run: record the jump (needs a real pre-mean and a real run, not a one-frame blip)
            val p = preC
            if (p != null && heldRun >= MIN_HELD_FRAMES) { jumpCount++; if (jumps.size < MAX_JUMPS) jumps.add(Jump(heldStartMs - startedAtMs, heldRun, agg.cMean - p, agg.rawMean - preRaw)) }
            heldRun = 0; preC = null
        }
        frames++; lastSerial = serial
        if (agg.rawMin < rawMin) rawMin = agg.rawMin
        if (agg.rawMax > rawMax) rawMax = agg.rawMax
        if (agg.cMin < cMin) cMin = agg.cMin
        if (agg.cMax > cMax) cMax = agg.cMax
        rawMeanSum += agg.rawMean; cMeanSum += agg.cMean
        val d = agg.cMean - welfordMean; welfordMean += d / frames; welfordM2 += d * (agg.cMean - welfordMean)
        if (nowMs - startedAtMs - driftSkipMs in 0 until settleWindowMs) { headSum += agg.cMean; headN++ }
        val w = ((nowMs - startedAtMs) / TRAJECTORY_WINDOW_MS).toInt().coerceIn(0, windowCount - 1)
        windowSum[w] += agg.cMean; windowN[w]++
        tail.addLast(Sample(nowMs, agg.rawMean, agg.cMean))
        while (tail.isNotEmpty() && nowMs - tail.first().t > settleWindowMs) tail.removeFirst()
        return false
    }

    /** One log line for the step; null when already closed. [endMs] is when the step ended (the full duration, an early gain switch, or subject end). */
    fun finish(endMs: Long): String? {
        if (closed) return null
        closed = true
        val elapsed = (endMs - startedAtMs).coerceIn(0, Long.MAX_VALUE)
        val complete = elapsed >= durationMs
        val head = "Gain step #$stepNumber $gainLabel " + (if (complete) "complete (${secs(durationMs)} s)" else "ended early after ${secs(elapsed)} s") + " [Subject #$subjectNumber]" + SimulatedData.note(simulated)
        val expected = if (fps > 0) elapsed * fps / 1000 else 0L
        // Samples are INCOMPLETE when under 90% of the native-rate frames expected for the elapsed time arrived at this gain (stalls, NUC holds, switch lag).
        val samples = if (expected <= 0) "" else if (frames < expected * 9 / 10) " samples=INCOMPLETE($frames of ~$expected expected)" else " samples=OK($frames of ~$expected expected)"
        val serialInfo = serialAccounting()
        if (frames == 0) { result = GainStepResult(stepNumber, gainLabel, complete, false, null, null); return "$head: no frames at this gain (otherGainFrames=$otherGain nucFrames=$nucFrames)$samples$serialInfo" }
        val n = tail.size
        val settledC = if (n == 0) null else tail.sumOf { it.cMean } / n
        result = GainStepResult(stepNumber, gainLabel, complete, !samples.contains("INCOMPLETE"), settledC, if (n == 0) null else tail.sumOf { it.rawMean } / n)
        val noise = if (frames > 1) " frameMeanSD=${f(kotlin.math.sqrt(welfordM2 / (frames - 1)), 3)} C" else ""
        val drift = if (settledC != null && headN > 0) " drift(settled-vs ${secs(driftSkipMs)}-${secs(driftSkipMs + settleWindowMs)} s)=${fmtFixed(settledC - headSum / headN, 3, signed = true)} C" else ""
        val settled = if (n == 0) "settled: none"
            else "settled(last ${secs(settleWindowMs)} s, frames=$n) rawMean=${f(tail.sumOf { it.rawMean } / n, 1)} C mean=${f(tail.sumOf { it.cMean } / n, 2)}"
        return "$head: frames=$frames otherGainFrames=$otherGain nucFrames=$nucFrames$samples$serialInfo raw[min=$rawMin mean=${f(rawMeanSum / frames, 1)} max=$rawMax] " +
            "C[min=${f(cMin.toDouble(), 2)} mean=${f(cMeanSum / frames, 2)} max=${f(cMax.toDouble(), 2)}] $settled$noise$drift${trajectory()}${shutterJumps()} (factory C, aggregates only)"
    }

    /** Mean per-frame C of each 10 s window up to the last one with data ("-" where a window had no genuine frame). */
    private fun trajectory(): String {
        val last = (0 until windowCount).lastOrNull { windowN[it] > 0 } ?: return ""
        return " trajectory(${secs(TRAJECTORY_WINDOW_MS)} s windows, C)=[" + (0..last).joinToString(", ") { if (windowN[it] == 0) "-" else f(windowSum[it] / windowN[it], 2) } + "]"
    }
    /** Jump across each shutter / hold event: first genuine frame after minus the ~1 s mean before; separates calibration steps from scene drift. */
    private fun shutterJumps(): String {
        if (jumpCount == 0) return " shutterJumps=none"
        val list = jumps.joinToString("; ") { "@${secs(it.atMs)}s held=${it.held} dC=${fmtFixed(it.dC, 2, signed = true)} dRaw=${fmtFixed(it.dRaw, 1, signed = true)}" }
        return " shutterJumps($jumpCount)=[$list" + (if (jumpCount > jumps.size) "; +${jumpCount - jumps.size} more" else "") + "]"
    }

    /**
     * ` serialSpan=N unseen=M`: N = first..last serial offered to this step (inclusive), M = N - (frames + otherGainFrames + nucFrames), i.e. frames
     * the source numbered but this step never received (UI poll overwrites and/or source-side gaps such as a shutter pause). Empty (omitted) when
     * serials did not strictly increase, fewer than one frame arrived, or the tally would be negative; diagnostic only, never feeds [samples].
     */
    private fun serialAccounting(): String {
        val first = firstOffered ?: return ""; val last = lastOffered ?: return ""
        if (!serialsIncreasing || offered == 0) return ""
        val span = last - first + 1
        val unseen = span - offered
        return if (unseen < 0) "" else " serialSpan=$span unseen=$unseen"
    }

    private fun secs(ms: Long) = f(ms / 1000.0, 1)
    private fun f(v: Double, d: Int) = fmtFixed(v, d)

    companion object {
        const val DURATION_MS = GainSequence.STEP_SECONDS * 1000L
        const val SETTLE_WINDOW_MS = 5_000L
        const val TRAJECTORY_WINDOW_MS = 10_000L
        /** Genuine frames averaged just before a shutter event, and the minimum held frames for a run to count as an event. */
        const val PRE_WINDOW_MS = 1_000L; const val PRE_FRAMES = 25; const val MIN_HELD_FRAMES = 3; const val MAX_JUMPS = 6
        /** Seconds ignored after a gain switch before the drift baseline window starts (switch freeze, quiet window and first shutter cycle). */
        const val DRIFT_SKIP_MS = 6_000L
    }
}

/** The per-subject gain test plan, defined once: High -> Low -> High -> Low, [STEP_SECONDS] each (display + statistics both read this). */
internal object GainSequence {
    const val STEP_SECONDS = 90
    /** true = High Gain. Two Low windows to compare against High, to tell drift from switch behaviour. */
    val PLAN = listOf(true, false, true, false)
}

/** Fixed-decimal formatting without platform String.format (commonMain). */
internal fun fmtFixed(v: Double, d: Int, signed: Boolean = false): String {
    var scale = 1L; repeat(d) { scale *= 10 }
    val r = kotlin.math.round(v * scale).toLong()
    val a = kotlin.math.abs(r)
    val sign = if (r < 0) "-" else if (signed) "+" else ""
    return sign + (a / scale) + (if (d > 0) "." + (a % scale).toString().padStart(d, '0') else "")
}

/** Settled outcome of one finished gain step, kept to build the end-of-subject comparison. */
internal class GainStepResult(val stepNumber: Int, val gainLabel: String, val complete: Boolean, val samplesOk: Boolean, val settledC: Double?, val settledRaw: Double?)

/**
 * One line comparing a subject's gain steps against its first step, in factory deg C (settled means). With no reference thermometer this
 * shows how High vs Low agree and how far the repeated High drifted. Steps that ended early or have incomplete samples are marked `*`.
 */
internal fun gainComparisonLine(subjectNumber: Int, results: List<GainStepResult>, simulated: Boolean = false): String? {
    val usable = results.filter { it.settledC != null }
    if (usable.size < 2) return null
    val first = usable.first()
    val parts = usable.joinToString(" | ") { r -> "#${r.stepNumber} ${r.gainLabel} ${fmtFixed(r.settledC!!, 2)} C" + if (!r.complete || !r.samplesOk) "*" else "" }
    val deltas = usable.drop(1).joinToString(", ") { r -> "#${r.stepNumber} ${r.gainLabel} ${fmtFixed(r.settledC!! - first.settledC!!, 2, signed = true)} C" }
    val flagged = if (usable.any { !it.complete || !it.samplesOk }) " (* = ended early or incomplete samples)" else ""
    return "Gain comparison [Subject #$subjectNumber]${SimulatedData.note(simulated)} settled means: $parts; vs step #${first.stepNumber}: $deltas$flagged (factory C, no reference)"
}
