package com.openirstudio.core

import kotlin.math.abs

/** Optional temporal noise reduction depth. [OFF] (the default) keeps the raw, zero-latency 25 Hz path untouched. */
enum class DenoiseMode(val label: String, val frames: Int) {
    OFF("Off", 1), LOW("Low (2-frame)", 2), HIGH("High (4-frame)", 4)
}

/**
 * Trailing frame average over the raw 16-bit matrix. A per-pixel motion gate keeps moving edges crisp (no ghosting):
 * any pixel that differs from the recent average by more than [gateRaw] (~1.5 degC) is passed through unfiltered,
 * and if more than a quarter of the image is "moving" the history is dropped entirely (scene cut / pan).
 */
class TemporalDenoiser(private val gateRaw: Int = 96) {
    private val history = ArrayList<IntArray>()

    fun reset() = history.clear()

    fun filter(cur: IntArray, depth: Int): IntArray {
        if (depth <= 1) { history.clear(); return cur }
        if (history.isNotEmpty() && history[0].size != cur.size) history.clear()
        val n = history.size
        val out = IntArray(cur.size)
        if (n == 0) {
            cur.copyInto(out)
        } else {
            var moving = 0
            for (i in cur.indices) {
                var sum = 0L
                for (h in history) sum += h[i]
                val histAvg = (sum / n).toInt()
                if (abs(cur[i] - histAvg) > gateRaw) { out[i] = cur[i]; moving++ }
                else out[i] = ((sum + cur[i]) / (n + 1)).toInt()
            }
            if (moving > cur.size / 4) history.clear()
        }
        history.add(cur.copyOf())
        while (history.size > depth - 1) history.removeAt(0)
        return out
    }
}
