package com.openir.core

import com.openir.settings.SUPER_RES_FACTOR

/**
 * CPU super-resolution: exact 2x Catmull-Rom (bicubic) upscale of the colourised frame followed by an adaptive,
 * halo-clamped unsharp mask. Display only: it consumes the packed ARGB image, never the radiometric matrix.
 *
 * All working buffers are allocated once per source size and reused, so steady-state [upscale] calls perform no heap
 * allocation (plain index loops, no lambdas or boxing). The returned array is owned by this instance and is overwritten by
 * the next call; copy it (or hand it straight to the bitmap factory) before upscaling again.
 */
class CpuSuperRes(private val amount: Float = 0.6f) {
    private var srcW = 0
    private var srcH = 0
    private var horizontal = FloatArray(0)   // 3 channels, outW x srcH
    private var bicubic = IntArray(0)        // outW x outH
    private var result = IntArray(0)         // outW x outH, returned to the caller

    /** Number of times the working buffers were (re)allocated; stays constant while the source size does. */
    var allocations = 0; private set
    val outWidth get() = srcW * SUPER_RES_FACTOR
    val outHeight get() = srcH * SUPER_RES_FACTOR

    private fun ensure(w: Int, h: Int) {
        if (w == srcW && h == srcH && result.isNotEmpty()) return
        srcW = w; srcH = h
        val ow = w * SUPER_RES_FACTOR; val oh = h * SUPER_RES_FACTOR
        horizontal = FloatArray(3 * ow * h)
        bicubic = IntArray(ow * oh)
        result = IntArray(ow * oh)
        allocations++
    }

    /** Upscales [src] (packed ARGB, [w] x [h]) to 2x and returns the reused output buffer of `2w x 2h` pixels. */
    fun upscale(src: IntArray, w: Int, h: Int): IntArray {
        require(src.size >= w * h && w > 0 && h > 0) { "source smaller than $w x $h" }
        ensure(w, h)
        val ow = outWidth; val oh = outHeight
        val hz = horizontal
        // Pass 1: horizontal. Output column 2x sits at source x - 0.25 (weights W75), column 2x+1 at x + 0.25 (weights W25).
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val x0 = if (x > 0) x - 1 else 0
                val x2 = if (x + 1 < w) x + 1 else w - 1
                val x3 = if (x + 2 < w) x + 2 else w - 1
                val p0 = src[row + x0]; val p1 = src[row + x]; val p2 = src[row + x2]; val p3 = src[row + x3]
                // Left output pixel (phase 0.75 between x-1 and x): taps x-2, x-1, x, x+1.
                val xm2 = if (x > 1) x - 2 else 0
                val q0 = src[row + xm2]
                for (c in 0 until 3) {
                    val sh = 16 - 8 * c
                    val a = (q0 shr sh) and 0xFF; val b = (p0 shr sh) and 0xFF; val cc = (p1 shr sh) and 0xFF; val d = (p2 shr sh) and 0xFF
                    hz[(y * ow + 2 * x) * 3 + c] = W75_0 * a + W75_1 * b + W75_2 * cc + W75_3 * d
                    val b2 = (p0 shr sh) and 0xFF; val e = (p3 shr sh) and 0xFF
                    hz[(y * ow + 2 * x + 1) * 3 + c] = W25_0 * b2 + W25_1 * cc + W25_2 * d + W25_3 * e
                }
            }
        }
        // Pass 2: vertical, clamped to 0..255, packed into [bicubic].
        val bic = bicubic
        for (y in 0 until h) {
            val ym2 = if (y > 1) y - 2 else 0
            val ym1 = if (y > 0) y - 1 else 0
            val yp1 = if (y + 1 < h) y + 1 else h - 1
            val yp2 = if (y + 2 < h) y + 2 else h - 1
            for (x in 0 until ow) {
                for (phase in 0..1) {
                    // Upper output row (phase 0.75): taps y-2..y+1; lower row (phase 0.25): taps y-1..y+2.
                    val ra: Int; val rb: Int; val rc: Int; val rd: Int
                    val w0: Float; val w1: Float; val w2: Float; val w3: Float
                    if (phase == 0) { ra = ym2; rb = ym1; rc = y; rd = yp1; w0 = W75_0; w1 = W75_1; w2 = W75_2; w3 = W75_3 }
                    else { ra = ym1; rb = y; rc = yp1; rd = yp2; w0 = W25_0; w1 = W25_1; w2 = W25_2; w3 = W25_3 }
                    // Anti-ringing: Catmull-Rom overshoots at hard edges, so each output stays within its 4 nearest source texels.
                    val sx = x shr 1
                    val xa = if (x and 1 == 0) (if (sx > 0) sx - 1 else 0) else sx
                    val xb = if (x and 1 == 0) sx else (if (sx + 1 < w) sx + 1 else w - 1)
                    val ya = if (phase == 0) (if (y > 0) y - 1 else 0) else y
                    val yb = if (phase == 0) y else yp1
                    val t0 = src[ya * w + xa]; val t1 = src[ya * w + xb]; val t2 = src[yb * w + xa]; val t3 = src[yb * w + xb]
                    var packed = 0xFF shl 24
                    for (c in 0 until 3) {
                        val sh = 16 - 8 * c
                        val v = w0 * hz[(ra * ow + x) * 3 + c] + w1 * hz[(rb * ow + x) * 3 + c] + w2 * hz[(rc * ow + x) * 3 + c] + w3 * hz[(rd * ow + x) * 3 + c]
                        val a0 = (t0 shr sh) and 0xFF; val a1 = (t1 shr sh) and 0xFF; val a2 = (t2 shr sh) and 0xFF; val a3 = (t3 shr sh) and 0xFF
                        var lo = a0; var hi = a0
                        if (a1 < lo) lo = a1; if (a1 > hi) hi = a1; if (a2 < lo) lo = a2; if (a2 > hi) hi = a2; if (a3 < lo) lo = a3; if (a3 > hi) hi = a3
                        val q = clamp255(v)
                        packed = packed or ((if (q < lo) lo else if (q > hi) hi else q) shl sh)
                    }
                    bic[(2 * y + phase) * ow + x] = packed
                }
            }
        }
        sharpen(bic, result, ow, oh)
        return result
    }

    /**
     * Adaptive unsharp mask against a [1 2 1] x [1 2 1] blur. Detail is boosted most at moderate contrast and fades out on
     * strong edges (which are already crisp), and every output channel is clamped to the 3x3 neighbourhood range of the
     * bicubic image so the filter can never overshoot (no halos / ringing around real thermal boundaries).
     */
    private fun sharpen(s: IntArray, d: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val yu = if (y > 0) y - 1 else 0
            val yd = if (y + 1 < h) y + 1 else h - 1
            for (x in 0 until w) {
                val xl = if (x > 0) x - 1 else 0
                val xr = if (x + 1 < w) x + 1 else w - 1
                val centre = s[y * w + x]
                var packed = 0xFF shl 24
                for (c in 0 until 3) {
                    val sh = 16 - 8 * c
                    val tl = (s[yu * w + xl] shr sh) and 0xFF; val tc = (s[yu * w + x] shr sh) and 0xFF; val tr = (s[yu * w + xr] shr sh) and 0xFF
                    val ml = (s[y * w + xl] shr sh) and 0xFF; val mc = (centre shr sh) and 0xFF; val mr = (s[y * w + xr] shr sh) and 0xFF
                    val bl = (s[yd * w + xl] shr sh) and 0xFF; val bc = (s[yd * w + x] shr sh) and 0xFF; val br = (s[yd * w + xr] shr sh) and 0xFF
                    val blur = (tl + 2 * tc + tr + 2 * ml + 4 * mc + 2 * mr + bl + 2 * bc + br) / 16f
                    val detail = mc - blur
                    val mag = if (detail < 0f) -detail else detail
                    val gain = amount * (1f - (mag / EDGE_KNEE).coerceAtMost(1f))
                    var lo = tl; var hi = tl
                    if (tc < lo) lo = tc; if (tc > hi) hi = tc; if (tr < lo) lo = tr; if (tr > hi) hi = tr
                    if (ml < lo) lo = ml; if (ml > hi) hi = ml; if (mc < lo) lo = mc; if (mc > hi) hi = mc; if (mr < lo) lo = mr; if (mr > hi) hi = mr
                    if (bl < lo) lo = bl; if (bl > hi) hi = bl; if (bc < lo) lo = bc; if (bc > hi) hi = bc; if (br < lo) lo = br; if (br > hi) hi = br
                    val v = clamp255(mc + gain * detail * SHARPEN_GAIN)
                    val clamped = if (v < lo) lo else if (v > hi) hi else v
                    packed = packed or (clamped shl sh)
                }
                d[y * w + x] = packed
            }
        }
    }

    private fun clamp255(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()

    private companion object {
        /** Catmull-Rom weights for fractional positions 0.25 and 0.75 (taps -1, 0, +1, +2 around the left sample). */
        const val W25_0 = -0.0703125f; const val W25_1 = 0.8671875f; const val W25_2 = 0.2265625f; const val W25_3 = -0.0234375f
        const val W75_0 = -0.0234375f; const val W75_1 = 0.2265625f; const val W75_2 = 0.8671875f; const val W75_3 = -0.0703125f
        /** Contrast (0..255) at which the unsharp gain has faded to zero. */
        const val EDGE_KNEE = 48f
        const val SHARPEN_GAIN = 2f
    }
}
