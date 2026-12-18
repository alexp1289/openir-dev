package com.openir.diag

import com.openir.core.HistogramEngine

/**
 * Feature-level diagnostics for display features (palettes, live histogram, line profile): small, low-rate events and a capture-only
 * summary, all through [OpenIrLogger]. They carry counts and geometry only: never temperatures, pixel data, raw settings text or
 * file names. The pure `core` classes stay log-free and just expose counters.
 */
object FeatureDiagnostics {
    const val SUMMARY_INTERVAL_MS = 30_000L
    private const val TAG_HISTOGRAM = "Histogram"
    private const val TAG_LINE = "Line"
    private const val TAG_SETTINGS = "Settings"

    /** Keeps only plain characters and caps the length; used for identifiers (exception class, enum names), never for free text. */
    fun safe(text: String?, max: Int = 80): String =
        (text ?: "").filter { it.isLetterOrDigit() || it in " _.:,=-()" }.take(max)

    /** Allows one action per [intervalMs]; the first call only starts the clock. Cheap enough to call on every frame. */
    class PeriodicGate(private val intervalMs: Long = SUMMARY_INTERVAL_MS) {
        private var last = Long.MIN_VALUE
        fun due(nowMs: Long): Boolean {
            if (last == Long.MIN_VALUE) { last = nowMs; return false }
            if (nowMs - last < intervalMs) return false
            last = nowMs; return true
        }
    }

    /** Palette values that were not used as saved (see `AppSettings.paletteFallbackNotes`); one INFO each, at load / import only. */
    fun settingsFallbacks(notes: List<String>, source: String) {
        for (n in notes) OpenIrLogger.i(TAG_SETTINGS, "$n ($source)")
    }

    /** One WARN-level event per throttle window, naming only the exception class (its message could carry arbitrary text); the worker keeps running. WARN saves a report, which is right for a real binning bug. */
    fun histogramError(t: Throwable) {
        OpenIrLogger.throttled(LogLevel.WARN, TAG_HISTOGRAM, "histogram.worker",
            "Histogram worker error (${safe(t::class.simpleName)}); worker keeps running. Exception text is omitted on purpose.")
    }

    fun histogramSummaryText(s: HistogramEngine.Stats) =
        "Histogram totals: submitted ${s.submitted}, computed ${s.computed}, exact repeats ${s.repeats}, errors ${s.errors}, result trails newest frame by ${s.lagFrames}"

    /** DEBUG: recorded only during a manual capture. */
    fun histogramSummary(s: HistogramEngine.Stats) {
        if (OpenIrLogger.isLoggable(LogLevel.DEBUG)) OpenIrLogger.d(TAG_HISTOGRAM, histogramSummaryText(s))
    }

    fun lineSummaryText(lookups: Int, resamples: Int, samples: Int, lengthPx: Float) =
        "Line totals: lookups $lookups, resamples $resamples (rest served from cache), now $samples samples over ${lengthPx.toInt()} px" +
            if (samples <= 1) " (single pixel: the plot is flat)" else ""

    /** DEBUG: recorded only during a manual capture. */
    fun lineSummary(lookups: Int, resamples: Int, samples: Int, lengthPx: Float) {
        if (OpenIrLogger.isLoggable(LogLevel.DEBUG)) OpenIrLogger.d(TAG_LINE, lineSummaryText(lookups, resamples, samples, lengthPx))
    }

    /** INFO lifecycle events, logged once per gesture / state change (never per pointer move or hover). */
    fun lineDrawn(lengthPx: Float, width: Int, height: Int) = OpenIrLogger.i(TAG_LINE, "Line probe drawn: ${lengthPx.toInt()} px on ${width}x$height")
    fun lineRemoved(reason: String) = OpenIrLogger.i(TAG_LINE, "Line probe removed ($reason)")
    fun lineRemapped() = OpenIrLogger.i(TAG_LINE, "Line probe remapped for orientation change")
    fun lineTooShort() = OpenIrLogger.d(TAG_LINE, "Line probe discarded: shorter than the minimum drag")

    private const val TAG_PERF = "Perf"

    private fun ms(v: Double) = ((v * 100).toLong() / 100.0).toString()

    fun lutSummaryText(s: com.openir.core.LutStats, calibration: com.openir.core.CalibrationLookupStats) =
        "Raw-to-temperature table: generation ${s.generation}, rebuilds ${s.builds} (last ${ms(s.lastBuildMs)} ms, slowest ${ms(s.maxBuildMs)} ms), " +
            "reused ${s.hits} times · calibration lookups: user values ${calibration.overrideHits}, remembered ${calibration.memoHits}, " +
            "store reads ${calibration.storeReads} (nothing saved ${calibration.defaultMisses})"

    fun roiSummaryText(active: Int, spots: Int, box: Int, line: Int, cache: com.openir.core.RoiStatsCache, staleDropped: Long): String {
        val t = cache.scanTimes.summary()
        return "Measurement scans: active shapes $active (spots $spots, box $box, line $line), box scans ${cache.scans}, served from memory ${cache.hits}, " +
            "scan time avg ${ms(t.avgMs)} ms · p95 ${ms(t.p95Ms)} ms · max ${ms(t.maxMs)} ms over the last ${t.window}, " +
            "late results dropped $staleDropped" + if (staleDropped == 0L) " (scans run inline, so none can arrive late)" else ""
    }

    fun csvSummaryText(s: com.openir.core.CsvQueueStats): String {
        val t = s.writeTimes.summary()
        return "CSV writer: rows queued ${s.enqueued}, written ${s.written} (${s.bytes} bytes, failed ${s.failures}), waiting now ${s.depth}, most waiting ${s.peakDepth}, " +
            "write time avg ${ms(t.avgMs)} ms · p95 ${ms(t.p95Ms)} ms · max ${ms(t.maxMs)} ms, dropped for a stalled drive ${s.dropped}" +
            if (s.lastFinishMs >= 0) ", file closed in ${ms(s.lastFinishMs)} ms" else ""
    }

    fun labelSummaryText(s: com.openir.core.LabelCacheStats) =
        "Overlay labels: ${s.measures} measured, text style reused ${s.styleReuses}, rebuilt ${s.styleBuilds} (the text layout cache itself is not observable)"

    /**
     * One block of INFO lines, tagged [simulatedNote] when the source is Demo Mode. Timing and counts only, so it is safe in any log;
     * recorded only while a manual capture is running (and always for a CSV that dropped rows).
     */
    fun perfSummary(reason: String, lines: List<String>, simulatedNote: String) {
        if (!OpenIrLogger.isLoggable(LogLevel.DEBUG)) return
        OpenIrLogger.d(TAG_PERF, "Optimization counters ($reason)$simulatedNote")
        for (l in lines) OpenIrLogger.d(TAG_PERF, l + simulatedNote)
    }

    /** WARN (saves a report): CSV rows were lost, either because a write failed or because the drive stalled and the queue filled. One per throttle window. */
    fun csvWriteLosses(failed: Long, dropped: Long) = OpenIrLogger.throttled(LogLevel.WARN, TAG_PERF, "csv.lost",
        "CSV rows were lost: $failed failed to write, $dropped dropped while the drive was not accepting writes. Check the save folder's storage.")

    /** The `Display:` line of the session header: which display features were in effect for this capture. */
    fun displayLine(palette: String, inverted: Boolean, favourites: Int, histogramOn: Boolean, lineTool: String) =
        "palette=${safe(palette, 24)}${if (inverted) " (inverted)" else ""}, favourites=$favourites, histogram=${if (histogramOn) "on" else "off"}, line tool=$lineTool"
}
