package com.openir.core

import com.openir.device.GainMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Bins frames on a background dispatcher so the Compose thread never pays for it.
 *
 * - **Conflated:** only the newest pending request is kept, so if the worker is busy (load, GC, slow device) older frames are skipped
 *   rather than queued; the plot just shows the latest finished frame. Nothing ever blocks the caller.
 * - **No redundant work:** [submit] drops a request identical to the previous one, and [HistogramCache] drops one identical to the
 *   published result. Counts live in two reused buffers; per new frame the only allocation is one small request object.
 * - **Immutable input:** a frame's `raw` array is never modified after it is published (orientation / denoise create new arrays), so the
 *   worker may read it without copying.
 *
 * [onResult] runs on the worker thread after each published result (bump a Compose state there).
 */
class HistogramEngine(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val cache: HistogramCache = HistogramCache(),
    /** Called on the worker thread when binning threw; the worker keeps running (the caller logs, this class stays log-free). */
    private val onError: (Throwable) -> Unit = {},
    private val onResult: () -> Unit = {},
) {
    /** Point-in-time counters for diagnostics (no pixel data): frames offered, exact repeats skipped, bins computed, worker errors, frames behind. */
    class Stats(val submitted: Int, val repeats: Int, val computed: Int, val errors: Int, val lagFrames: Long)

    // UI-thread counters ([errors] is written by the worker only).
    private var submitted = 0; private var repeats = 0
    @Volatile private var errors = 0

    /** Set by the plot while it is actually on screen; while false [submit] does nothing (HUD hidden / Clean View / feature off). */
    @Volatile var active = false
    /** Bin count (64..128) chosen by the plot from its width. */
    @Volatile var bins = 96
        set(v) { field = v.coerceIn(HistogramConfig.MIN_BINS, HistogramConfig.MAX_BINS) }

    private class Request(val raw: IntArray, val cameraId: String, val gain: GainMode, val serial: Long, val denoise: Int, val bins: Int, val lo: Int, val hi: Int)

    private val channel = Channel<Request>(Channel.CONFLATED)
    // Last request handed to the worker (UI thread only): used to drop exact repeats before allocating anything.
    private var lastCamera: String? = null; private var lastGain: GainMode? = null; private var lastSerial = -1L
    private var lastDenoise = -1; private var lastBins = -1; private var lastLo = 0; private var lastHi = 0

    private val job = scope.launch(dispatcher) {
        for (r in channel) {
            val before = cache.computations
            try {
                cache.update(r.raw, r.cameraId, r.gain, r.serial, r.denoise, r.bins, r.lo, r.hi)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                errors++ // a bad frame must not end the worker for the rest of the session
                runCatching { onError(e) }
                continue
            }
            if (cache.computations != before) onResult()
        }
    }

    /** Latest finished result (may lag the newest frame by a frame or two under load). */
    val result: HistogramBuffer get() = cache.current

    /**
     * Queues binning of [raw] over the domain from [HistogramRange.of]. Cheap and non-blocking; call once per new frame.
     * [dataMin] / [dataMax] are the frame's extremes (already computed by the analyzer), [spanLo] / [spanHi] the colour span.
     */
    fun submit(raw: IntArray, cameraId: String, gain: GainMode, serial: Long, denoise: Int, dataMin: Int, dataMax: Int, spanLo: Int, spanHi: Int) {
        if (!active) return
        val range = HistogramRange.of(dataMin, dataMax, spanLo, spanHi)
        val b = bins
        if (serial == lastSerial && gain == lastGain && denoise == lastDenoise && b == lastBins && range.first == lastLo && range.last == lastHi && cameraId == lastCamera) { repeats++; return }
        submitted++
        lastCamera = cameraId; lastGain = gain; lastSerial = serial; lastDenoise = denoise; lastBins = b; lastLo = range.first; lastHi = range.last
        channel.trySend(Request(raw, cameraId, gain, serial, denoise, b, range.first, range.last))
    }

    /** Counters since this engine was created; [Stats.lagFrames] is how many frames the published result trails the newest submitted one. */
    fun stats() = Stats(submitted, repeats, cache.computations, errors, if (lastSerial < 0) 0L else (lastSerial - result.serial).coerceAtLeast(0L))

    /** Camera swap / feature off: drop the published result and the repeat filter so the next frame recomputes from scratch. */
    fun reset() { cache.invalidate(); lastSerial = -1; lastCamera = null; lastGain = null; lastBins = -1 }

    fun close() { channel.close(); job.cancel() }
}
