package com.openir.core

import kotlin.math.abs

/**
 * Continuous audio timeline for a narrated recording. Audio PTS is derived from the number of samples handed to the encoder
 * (so it is always non-decreasing and gap-free), while the capture clock — the same monotonic clock the video frames are stamped
 * with — is only used to *detect* real discontinuities and correct them by inserting silence (data was lost) or dropping samples
 * (audio ran ahead). Scheduler jitter is one-sided (reads return late, never early), so small corrections only fire when a whole
 * window of chunks agrees; large gaps (a real overrun or stall) are corrected immediately. Timestamps are never shifted.
 */
class AudioTimeline(
    val sampleRate: Int,
    private val thresholdUs: Long = 30_000,
    private val hardGapUs: Long = 250_000,
    private val window: Int = 10,
) {
    /** What to do with one captured chunk: feed [silence] zero samples first, after dropping [drop] samples from the chunk start. */
    class Step(val silence: Int, val drop: Int)

    var emittedSamples = 0L; private set
    private var first = true
    private val gaps = ArrayDeque<Long>()

    /** Presentation time (µs since the recording reference) of the next sample to be encoded. */
    fun positionUs(): Long = emittedSamples * 1_000_000L / sampleRate

    /** Decides how to place a chunk of [samples] that finished arriving at [chunkEndUs] (µs since the recording reference). */
    fun plan(samples: Int, chunkEndUs: Long): Step {
        val chunkStartUs = chunkEndUs - samples * 1_000_000L / sampleRate
        val gap = chunkStartUs - positionUs()
        var correctionUs = 0L
        if (first) { first = false; correctionUs = gap } // microphone start-up latency becomes leading silence
        else if (abs(gap) >= hardGapUs) correctionUs = gap
        else {
            gaps.addLast(gap)
            if (gaps.size > window) gaps.removeFirst()
            if (gaps.size == window) {
                val lo = gaps.min(); val hi = gaps.max()
                if (lo > thresholdUs) correctionUs = lo else if (hi < -thresholdUs) correctionUs = hi
            }
        }
        if (correctionUs != 0L) gaps.clear()
        val n = correctionUs * sampleRate / 1_000_000L
        return when {
            n > 0 -> Step(n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 0)
            n < 0 -> Step(0, (-n).coerceAtMost(samples.toLong()).toInt())
            else -> Step(0, 0)
        }
    }

    fun advance(samples: Int) { emittedSamples += samples }
}

/**
 * Releases encoded samples to the muxer in globally non-decreasing timestamp order. A sample is only written once every active
 * track has a sample queued (or has ended), so the muxer never sees audio running ahead of video or the reverse. Per-track
 * timestamps are clamped to be non-decreasing. [pump] is called by the owner only when the muxer can accept data.
 *
 * An optional track that goes quiet would hold the others back (and grow their queues without bound), so [dropStalled] abandons
 * it after a while; its queue is empty at that point, so the others flush immediately.
 */
class SampleInterleaver<T>(
    trackCount: Int,
    activeTracks: Set<Int>,
    private val clockUs: () -> Long = { 0L },
    private val sink: (track: Int, ptsUs: Long, item: T) -> Unit,
) {
    private val queues = Array(trackCount) { ArrayDeque<Pair<Long, T>>() }
    private val active = BooleanArray(trackCount) { it in activeTracks }
    private val abandoned = BooleanArray(trackCount)
    private val lastPts = LongArray(trackCount) { Long.MIN_VALUE }
    /** Clock time (µs) a track was activated or last delivered a sample; the stall timer runs from here. */
    private val lastSeenUs = LongArray(trackCount) { clockUs() }

    fun activate(track: Int) { active[track] = true; lastSeenUs[track] = clockUs() }

    /**
     * Abandons [track] when it is active, has no queued sample and has delivered nothing for [timeoutUs] (or never delivered since
     * activation). Later samples for it are ignored. Returns true if it was dropped; call [pump] afterwards to flush the others.
     * Only call this for an optional track (audio): dropping the primary track would end the recording.
     */
    fun dropStalled(track: Int, timeoutUs: Long): Boolean {
        if (!active[track] || queues[track].isNotEmpty() || clockUs() - lastSeenUs[track] < timeoutUs) return false
        active[track] = false; abandoned[track] = true
        return true
    }

    /** No more samples will arrive on [track]; it no longer holds back the others. */
    fun end(track: Int) { active[track] = false }

    fun offer(track: Int, ptsUs: Long, item: T) {
        if (abandoned[track]) return
        lastSeenUs[track] = clockUs()
        val p = maxOf(ptsUs, lastPts[track])
        lastPts[track] = p
        queues[track].addLast(p to item)
    }

    fun pump() {
        while (true) {
            if (queues.indices.any { active[it] && queues[it].isEmpty() }) return
            var best = -1
            for (t in queues.indices) {
                val head = queues[t].firstOrNull() ?: continue
                if (best < 0 || head.first < queues[best].first().first) best = t
            }
            if (best < 0) return
            val (pts, item) = queues[best].removeFirst()
            sink(best, pts, item)
        }
    }
}
