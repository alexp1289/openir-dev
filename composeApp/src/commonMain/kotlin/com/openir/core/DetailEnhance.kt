package com.openir.core

import com.openir.settings.SuperResMode

/** Which implementation renders Detail Enhancement (DDE) for the current frame. */
enum class DdeBackend { NONE, CPU, GPU }

/**
 * Detail Enhancement (DDE): display-only local contrast. `enhanced = clamp(base + k * (src - base), 0, 1)` where `base` is an
 * edge-preserving (range-weighted) local mean and `k = 1 + GAIN * strength`, so 0 % is the identity and strong edges (hot
 * spots) get almost no boost, which avoids halos. It runs after temporal denoising and before colour mapping / super
 * resolution, on a separate display buffer: spot meters, ROI, isotherms, CSV and saved data keep using the native matrix.
 */
object DetailEnhance {
    /** Extra contrast multiplier reached at 100 %. */
    const val GAIN = 3f
    /** Range sigma of the edge-preserving weight, as a fraction of the display span. */
    const val SIGMA = 0.12f
    const val STEP_PERCENT = 5
    const val MAX_PERCENT = 100

    /** Snaps a requested percentage to the 0..100 % slider grid (steps of 5). */
    fun snapPercent(p: Int): Int = (roundHalfUp(p.coerceIn(0, MAX_PERCENT) / STEP_PERCENT.toFloat()) * STEP_PERCENT).coerceIn(0, MAX_PERCENT)
    private fun roundHalfUp(v: Float): Int = (v + 0.5f).toInt()

    fun strengthOf(percent: Int): Float = snapPercent(percent) / MAX_PERCENT.toFloat()

    /**
     * GPU DDE needs the AGSL pipeline and a GPU draw path (Super Resolution Off or GPU). With CPU super resolution the CPU
     * enhancer runs instead, so the 2x image is built from the enhanced buffer.
     */
    fun backend(supportsGpu: Boolean, superRes: SuperResMode, strength: Float): DdeBackend = when {
        strength <= 0f -> DdeBackend.NONE
        supportsGpu && superRes != SuperResMode.CPU -> DdeBackend.GPU
        else -> DdeBackend.CPU
    }
}

/**
 * Zero-allocation CPU enhancer. One normalised work buffer is allocated per frame size and reused; [enhance] then performs
 * no heap allocation. Uses a 3x3 window up to 50 % strength and 5x5 above.
 */
class CpuDetailEnhancer {
    private var norm = FloatArray(0)
    /** Times the work buffer was (re)allocated; constant while the frame size is. */
    var allocations = 0; private set

    /**
     * Enhances [raw] (w x h sensor counts) as displayed over [lo]..[hi] and writes display counts to [out] (same size).
     * Output always stays within [lo]..[hi]. [strength] <= 0 copies the input unchanged.
     */
    fun enhance(raw: IntArray, w: Int, h: Int, lo: Int, hi: Int, strength: Float, out: IntArray) {
        val n = w * h
        require(raw.size >= n && out.size >= n && w > 0 && h > 0)
        if (strength <= 0f) { copyInts(raw, out, n); return }
        if (norm.size != n) { norm = FloatArray(n); allocations++ }
        val span = (hi - lo).coerceAtLeast(1).toFloat()
        val nm = norm
        for (i in 0 until n) nm[i] = ((raw[i] - lo) / span).coerceIn(0f, 1f)
        val r = if (strength > 0.5f) 2 else 1
        val k = 1f + DetailEnhance.GAIN * strength.coerceAtMost(1f)
        val inv = 1f / DetailEnhance.SIGMA
        for (y in 0 until h) for (x in 0 until w) {
            val c = nm[y * w + x]
            var sum = 0f; var wsum = 0f
            for (dy in -r..r) {
                val yy = (y + dy).coerceIn(0, h - 1)
                for (dx in -r..r) {
                    val v = nm[yy * w + (x + dx).coerceIn(0, w - 1)]
                    val d = (v - c) * inv
                    val wt = 1f / (1f + d * d)
                    sum += v * wt; wsum += wt
                }
            }
            val base = sum / wsum
            val e = (base + k * (c - base)).coerceIn(0f, 1f)
            out[y * w + x] = lo + (e * span + 0.5f).toInt()
        }
    }

    private fun copyInts(src: IntArray, dst: IntArray, n: Int) { for (i in 0 until n) dst[i] = src[i] }
}
