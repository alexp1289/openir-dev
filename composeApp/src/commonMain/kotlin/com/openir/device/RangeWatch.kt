package com.openir.device

/**
 * Turns "this frame lies outside the profile's declared temperature range" into a handful of log lines per episode instead of one
 * every few seconds. An episode starts when a reading leaves the range (for a gain mode), is summarised at most every
 * [summaryMs] while it lasts (extremes seen, frames affected) and ends with one line when readings are back inside. A gain change
 * ends the running episode. Camera-agnostic: it only sees the converted extremes and the range the profile declares.
 */
internal class RangeWatch(private val slackC: Double, private val summaryMs: Long = SUMMARY_MS, private val settleMs: Long = SETTLE_MS) {
    private var insideSince = -1L
    private var key: String? = null
    private var startedAt = 0L
    private var lastSummaryAt = 0L
    private var lo = Double.MAX_VALUE
    private var hi = -Double.MAX_VALUE
    private var frames = 0

    /** Returns the lines to log for this frame (empty most of the time). */
    fun observe(gainKey: String, range: ClosedFloatingPointRange<Double>, tLo: Double, tHi: Double, nowMs: Long): List<String> {
        val out = ArrayList<String>(1)
        val outside = tLo < range.start - slackC || tHi > range.endInclusive + slackC
        val rangeText = "${range.start.toInt()}..${range.endInclusive.toInt()} C"
        if (key != null && key != gainKey) { out += close("gain changed", nowMs); }
        if (outside) {
            if (key == null) {
                key = gainKey; startedAt = nowMs; lastSummaryAt = nowMs; lo = tLo; hi = tHi; frames = 0
                out += "Reading outside the declared $gainKey range $rangeText: ${tLo.toInt()}..${tHi.toInt()} C (factory calibration does not cover this; values there are extrapolated). Summaries follow at most every ${summaryMs / 1000} s."
            }
            frames++; if (tLo < lo) lo = tLo; if (tHi > hi) hi = tHi
            if (nowMs - lastSummaryAt >= summaryMs) { lastSummaryAt = nowMs; out += "Still outside the $gainKey range $rangeText for ${(nowMs - startedAt) / 1000} s: extremes ${lo.toInt()}..${hi.toInt()} C over $frames frames" }
            insideSince = -1L
        } else if (key != null) {
            // Readings hovering at the range edge flip in and out every frame: the episode only ends after they stayed inside for [settleMs].
            if (insideSince < 0) insideSince = nowMs
            if (nowMs - insideSince >= settleMs) out += close("readings back inside $rangeText", nowMs)
        }
        return out
    }

    private fun close(reason: String, nowMs: Long): String {
        val s = "Out-of-range episode ended ($reason): $frames frames over ${(nowMs - startedAt) / 1000.0} s, extremes ${lo.toInt()}..${hi.toInt()} C"
        key = null; frames = 0; insideSince = -1L
        return s
    }

    companion object {
        const val SUMMARY_MS = 60_000L
        /** Readings must stay inside the range this long before an out-of-range episode counts as over. */
        const val SETTLE_MS = 2_000L
    }
}
