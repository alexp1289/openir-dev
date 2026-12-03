package com.openirstudio.core

import kotlin.math.abs

/** Sobel edge map of an ARGB frame as a transparent-background white-line image (for the visible-light edge overlay). */
fun sobelEdges(argb: IntArray, w: Int, h: Int): IntArray {
    val gray = IntArray(w * h) { val p = argb[it]; (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8 }
    val out = IntArray(w * h)
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
        val i = y * w + x
        val gx = -gray[i - w - 1] + gray[i - w + 1] - 2 * gray[i - 1] + 2 * gray[i + 1] - gray[i + w - 1] + gray[i + w + 1]
        val gy = -gray[i - w - 1] - 2 * gray[i - w] - gray[i - w + 1] + gray[i + w - 1] + 2 * gray[i + w] + gray[i + w + 1]
        val m = ((abs(gx) + abs(gy)) / 2).coerceAtMost(255)
        out[i] = if (m > 40) ((m.coerceAtLeast(110) shl 24) or 0xFFFFFF) else 0
    }
    return out
}
