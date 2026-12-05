package com.openir.core

import com.openir.device.ThermalFrame

class Marker(val x: Int, val y: Int, val raw: Int)

/** Measurements read exclusively from the unscaled native sensor matrix. */
class FrameAnalysis(
    val frame: ThermalFrame,
    val min: Marker,
    val max: Marker,
    val center: Marker,
    val avgRaw: Double,
    val user: Marker?,
)

object Analyzer {
    fun analyze(frame: ThermalFrame, userSpot: Pair<Int, Int>?): FrameAnalysis {
        val w = frame.profile.width; val h = frame.profile.height
        val raw = frame.raw
        var minV = Int.MAX_VALUE; var maxV = Int.MIN_VALUE; var minI = 0; var maxI = 0; var sum = 0L
        for (i in raw.indices) {
            val v = raw[i]; sum += v
            if (v < minV) { minV = v; minI = i }
            if (v > maxV) { maxV = v; maxI = i }
        }
        fun at(x: Int, y: Int) = Marker(x, y, raw[y * w + x])
        val user = userSpot?.let { (x, y) -> if (x in 0 until w && y in 0 until h) at(x, y) else null }
        return FrameAnalysis(frame, at(minI % w, minI / w), at(maxI % w, maxI / w), at(w / 2, h / 2), sum.toDouble() / raw.size, user)
    }

    /** Maps raw words to ARGB using the palette LUT over [lo]..[hi] (raw units). */
    fun colorize(frame: ThermalFrame, lo: Int, hi: Int, lut: IntArray, out: IntArray) = colorize(frame.raw, lo, hi, lut, out)

    /** Same mapping for a bare raw / display-count array. */
    fun colorize(raw: IntArray, lo: Int, hi: Int, lut: IntArray, out: IntArray) {
        val span = (hi - lo).coerceAtLeast(1)
        for (i in raw.indices) {
            val idx = ((raw[i] - lo).toLong() * 255 / span).toInt().coerceIn(0, 255)
            out[i] = lut[idx]
        }
    }
}
