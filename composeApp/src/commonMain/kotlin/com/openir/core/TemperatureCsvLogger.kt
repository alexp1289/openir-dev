package com.openir.core

import kotlinx.coroutines.launch

/** Where CSV bytes go (a [com.openir.platform.StorageOutput] in the app, a buffer in tests). */
interface CsvSink {
    fun write(bytes: ByteArray)
    /** Publishes the file (idempotent, called once on stop). */
    fun finish()
}

/** One live radiometric sample, all temperatures in Celsius (the logger converts to the display unit). */
data class CsvSample(val centerC: Double, val maxC: Double, val minC: Double, val emissivity: Double)

/** Selectable CSV sampling rates (Settings). */
enum class CsvRate(val label: String, val ms: Long) { HALF("0.5 s", 500), ONE("1 s", 1000), TWO("2 s", 2000), FIVE("5 s", 5000) }

/**
 * Time-series CSV of live frame statistics: a few bytes per sample instead of a video. RFC 4180: header row, CRLF line
 * endings, fields quoted when they contain a comma, quote or line break. Temperatures are in the active display [unit],
 * 2 decimals; `delta_temp` is `max_temp - min_temp` of the written (rounded) values so every row is self-consistent.
 *
 * Rows are pushed to the sink every [flushIntervalMs] (and on [stop]) so a crash or yanked cable loses at most that window.
 */
class TemperatureCsvLogger(
    private val sink: CsvSink,
    private val unit: TempUnit,
    val intervalMs: Long = CsvRate.ONE.ms,
    private val startMs: Long,
    private val flushIntervalMs: Long = 2_000,
) {
    var samples = 0; private set
    val isOpen get() = !stopped
    private var stopped = false
    private var lastSampleMs = Long.MIN_VALUE
    private var lastFlushMs = startMs
    private val pending = StringBuilder()

    init { pending.append(HEADER).append(EOL); flush(startMs) }

    /**
     * True when a frame offered at [nowMs] would be written. The caller checks this first so that the timestamp string and the Celsius
     * conversions are only built for the frames that actually become rows (about one in 25 at the default rate), not for every frame.
     */
    fun due(nowMs: Long): Boolean = !stopped && (lastSampleMs == Long.MIN_VALUE || nowMs - lastSampleMs >= intervalMs)

    /** Offers the live frame at [nowMs]; records it only when [intervalMs] has passed since the last row. Returns true when a row was written. */
    fun offer(nowMs: Long, isoTimestamp: String, s: CsvSample): Boolean {
        if (stopped) return false
        if (lastSampleMs != Long.MIN_VALUE && nowMs - lastSampleMs < intervalMs) return false
        lastSampleMs = nowMs
        pending.append(row(isoTimestamp, (nowMs - startMs) / 1000.0, unit, s)).append(EOL)
        samples++
        if (nowMs - lastFlushMs >= flushIntervalMs) flush(nowMs)
        return true
    }

    /** Flushes any buffered rows and finalises the file. Safe to call more than once. */
    fun stop() {
        if (stopped) return
        stopped = true
        flush(lastFlushMs)
        runCatching { sink.finish() }
    }

    private fun flush(nowMs: Long) {
        if (pending.isEmpty()) return
        sink.write(pending.toString().encodeToByteArray()); pending.clear(); lastFlushMs = nowMs
    }

    companion object {
        const val HEADER = "timestamp_iso,elapsed_sec,unit,center_temp,max_temp,min_temp,delta_temp,emissivity"
        const val EOL = "\r\n"

        /** RFC 4180 field escaping. */
        fun field(v: String) = if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v

        private fun round2(v: Double) = kotlin.math.round(v * 100.0) / 100.0

        fun row(iso: String, elapsedSec: Double, unit: TempUnit, s: CsvSample): String {
            val max = round2(unit.fromCelsius(s.maxC)); val min = round2(unit.fromCelsius(s.minC))
            return listOf(
                iso, formatFixed(elapsedSec, 2), unit.symbol,
                formatFixed(round2(unit.fromCelsius(s.centerC)), 2), formatFixed(max, 2), formatFixed(min, 2), formatFixed(round2(max - min), 2),
                formatFixed(s.emissivity, 2),
            ).joinToString(",") { field(it) }
        }

        /** `openir_temp_YYYYMMDD_HHMMSS.csv` (saved inside the `CSV/` folder). */
        fun fileName(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): String {
            fun p(v: Int, n: Int = 2) = v.toString().padStart(n, '0')
            return "openir_temp_${p(year, 4)}${p(month)}${p(day)}_${p(hour)}${p(minute)}${p(second)}.csv"
        }
    }
}

/**
 * Moves a [CsvSink]'s file writes off the caller's thread. [write] and [finish] only queue (they never block), and one worker on
 * [dispatcher] performs them in order, so a slow SD card or network share can no longer stall the frame pump. If [scope] is canceled
 * (the app is closing) the worker still writes what is queued and finishes the file. Rows are about 100 bytes a second, so the
 * unbounded queue stays tiny even if the storage stalls for a while.
 */
class AsyncCsvSink(
    private val delegate: CsvSink,
    scope: kotlinx.coroutines.CoroutineScope,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    /** Counters for diagnostics (queue depth, write timing, drops). */
    val stats: CsvQueueStats = CsvQueueStats(),
    /**
     * Backpressure limit: when the storage stalls and this many writes are already waiting, further rows are dropped (and counted)
     * instead of growing memory without bound. A row is about 100 bytes at one row per 0.5 s or slower, so this is hours of a stall.
     */
    private val maxQueued: Long = MAX_QUEUED,
) : CsvSink {
    private val queue = kotlinx.coroutines.channels.Channel<ByteArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private fun perform(b: ByteArray) {
        var ok = true
        stats.writeTimes.time { ok = runCatching { delegate.write(b) }.isSuccess }
        stats.noteWrite(b.size, ok)
    }
    // ATOMIC: even when the scope is canceled before the worker first runs, the body starts, so queued rows are still written and the file is finished.
    private val worker = scope.launch(dispatcher, start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
        try {
            for (b in queue) perform(b)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                while (true) { val b = queue.tryReceive().getOrNull() ?: break; perform(b) }
                val t0 = kotlin.time.TimeSource.Monotonic.markNow()
                runCatching { delegate.finish() }
                stats.noteFinish(t0.elapsedNow().inWholeNanoseconds / 1e6)
            }
        }
    }

    override fun write(bytes: ByteArray) {
        if (!stats.tryEnqueue(maxQueued)) return
        if (queue.trySend(bytes).isFailure) stats.undoEnqueue()
    }
    override fun finish() { queue.close() }
    /** Suspends until every queued write has been performed and the file is finished (after [finish]). */
    suspend fun awaitFinished() = worker.join()

    companion object { const val MAX_QUEUED = 10_000L }
}
