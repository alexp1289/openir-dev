package com.openir.core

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
