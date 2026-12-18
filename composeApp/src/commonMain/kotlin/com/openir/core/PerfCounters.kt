package com.openir.core

import kotlin.time.TimeSource

/**
 * Cheap counters that let a diagnostic capture confirm the display / measurement optimizations are doing what they should.
 * They are plain numbers and durations only: no temperatures, pixels, file names, or settings text. The `core` classes stay
 * log-free; `FeatureDiagnostics` turns a snapshot into log lines, and only while a manual capture is recording.
 *
 * Every counter has ONE writing thread (named on each class), which keeps the hot paths free of locks and atomics. Readers on another
 * thread may see a value that is a moment old, which is fine for a diagnostic summary.
 */

/** Summary of the most recent durations in a [DurationWindow]. */
class DurationSummary(val total: Long, val window: Int, val avgMs: Double, val p95Ms: Double, val maxMs: Double) {
    companion object { val EMPTY = DurationSummary(0, 0, 0.0, 0.0, 0.0) }
}

/** Rolling window of the last [capacity] durations in nanoseconds. Single writer; [summary] may run on another thread. */
class DurationWindow(private val capacity: Int = 128) {
    private val ns = LongArray(capacity)
    @kotlin.concurrent.Volatile private var written = 0L

    fun record(durationNs: Long) { ns[(written % capacity).toInt()] = durationNs; written++ }

    /** Times [block] and records it. */
    inline fun <T> time(block: () -> T): T {
        val t0 = TimeSource.Monotonic.markNow()
        val r = block()
        record(t0.elapsedNow().inWholeNanoseconds)
        return r
    }

    fun summary(): DurationSummary {
        val total = written
        val n = minOf(total, capacity.toLong()).toInt()
        if (n == 0) return DurationSummary.EMPTY
        val copy = ns.copyOf(n); copy.sort()
        val p95 = copy[((n * 95 + 99) / 100 - 1).coerceIn(0, n - 1)]
        return DurationSummary(total, n, copy.sum() / n / 1e6, p95 / 1e6, copy[n - 1] / 1e6)
    }
}

/** Raw -> Celsius table accounting. Written by the UI thread. [generation] is the id of the table currently in use (0 = none yet). */
class LutStats {
    var builds = 0L; private set
    var hits = 0L; private set
    var lastBuildMs = 0.0; private set
    var maxBuildMs = 0.0; private set
    val generation: Long get() = builds
    fun noteHit() { hits++ }
    fun noteBuild(ms: Double) { builds++; lastBuildMs = ms; if (ms > maxBuildMs) maxBuildMs = ms }
}

/**
 * How `AppSettings.calibration()` was answered. [overrideHits]: a user value held in memory. [memoHits]: a remembered store read
 * (including "nothing saved"). [storeReads]: the settings store was actually read; [defaultMisses] of those found nothing saved.
 * Called from any thread without a lock, so under heavy contention a count can be slightly low.
 */
class CalibrationLookupStats {
    @kotlin.concurrent.Volatile var overrideHits = 0L; private set
    @kotlin.concurrent.Volatile var memoHits = 0L; private set
    @kotlin.concurrent.Volatile var storeReads = 0L; private set
    @kotlin.concurrent.Volatile var defaultMisses = 0L; private set
    fun noteOverride() { overrideHits++ }
    fun noteMemo() { memoHits++ }
    fun noteStoreRead(foundNothing: Boolean) { storeReads++; if (foundNothing) defaultMisses++ }
}

/** Overlay text accounting: how often the remembered `TextStyle` was reused versus built. Approximate (several draw paths share it). */
class LabelCacheStats {
    @kotlin.concurrent.Volatile var styleReuses = 0L; private set
    @kotlin.concurrent.Volatile var styleBuilds = 0L; private set
    fun noteReuse() { styleReuses++ }
    fun noteBuild() { styleBuilds++ }
    /** Every label measurement asks for a style once, so this is the number of label measurements. */
    val measures: Long get() = styleReuses + styleBuilds
}

/**
 * Background CSV writer accounting. Two writers, each owning its own fields: the frame pump owns [enqueued], [dropped] and [peakDepth];
 * the writer worker owns [written], [bytes], [failures], [lastFinishMs] and [writeTimes]. Queue depth is the difference.
 */
class CsvQueueStats {
    @kotlin.concurrent.Volatile var enqueued = 0L; private set
    @kotlin.concurrent.Volatile var dropped = 0L; private set
    @kotlin.concurrent.Volatile var peakDepth = 0L; private set
    @kotlin.concurrent.Volatile var written = 0L; private set
    @kotlin.concurrent.Volatile var bytes = 0L; private set
    @kotlin.concurrent.Volatile var failures = 0L; private set
    @kotlin.concurrent.Volatile var lastFinishMs = -1.0; private set
    val writeTimes = DurationWindow(64)

    val depth: Long get() = (enqueued - written).coerceAtLeast(0)
    /** Producer side. Returns false (and counts a drop) when [depth] has reached [maxDepth]. */
    fun tryEnqueue(maxDepth: Long): Boolean {
        if (depth >= maxDepth) { dropped++; return false }
        enqueued++; val d = depth; if (d > peakDepth) peakDepth = d
        return true
    }
    /** Producer side: the channel refused the item after [tryEnqueue] accepted it. */
    fun undoEnqueue() { enqueued-- }
    fun noteWrite(size: Int, ok: Boolean) { written++; bytes += size; if (!ok) failures++ }
    fun noteFinish(ms: Double) { lastFinishMs = ms }
}
