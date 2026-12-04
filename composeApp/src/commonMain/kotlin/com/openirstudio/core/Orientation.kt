package com.openirstudio.core

/** Clockwise display rotation of the thermal image. */
enum class Rotation(val degrees: Int) {
    R0(0), R90(90), R180(180), R270(270);

    val next get() = entries[(ordinal + 1) % entries.size]
    companion object { fun fromDegrees(d: Int) = entries.firstOrNull { it.degrees == ((d % 360) + 360) % 360 } ?: R0 }
}

/**
 * Display orientation of the native sensor matrix: mirror first (in the sensor's own frame), then rotate clockwise.
 * Applied once to the raw matrix, so every consumer (analysis, markers, snapshots, video, 3D, taps) sees the same oriented frame.
 * Pure geometry: it knows nothing about any camera.
 */
data class Orientation(val rotation: Rotation = Rotation.R0, val mirrorH: Boolean = false, val mirrorV: Boolean = false) {
    val isIdentity get() = rotation == Rotation.R0 && !mirrorH && !mirrorV
    /** True when width and height swap on display (90 / 270). */
    val swapsAxes get() = rotation == Rotation.R90 || rotation == Rotation.R270

    /** Displayed (width, height) of a native [w] x [h] matrix. */
    fun displaySize(w: Int, h: Int) = if (swapsAxes) h to w else w to h

    /** Native pixel (x, y) of a [w] x [h] matrix -> displayed pixel. */
    fun toDisplay(x: Int, y: Int, w: Int, h: Int): Pair<Int, Int> {
        val mx = if (mirrorH) w - 1 - x else x
        val my = if (mirrorV) h - 1 - y else y
        return when (rotation) {
            Rotation.R0 -> mx to my
            Rotation.R90 -> (h - 1 - my) to mx
            Rotation.R180 -> (w - 1 - mx) to (h - 1 - my)
            Rotation.R270 -> my to (w - 1 - mx)
        }
    }

    /** Displayed pixel -> native pixel of the [w] x [h] matrix (exact inverse of [toDisplay]). */
    fun toNative(dx: Int, dy: Int, w: Int, h: Int): Pair<Int, Int> {
        val (mx, my) = when (rotation) {
            Rotation.R0 -> dx to dy
            Rotation.R90 -> dy to (h - 1 - dx)
            Rotation.R180 -> (w - 1 - dx) to (h - 1 - dy)
            Rotation.R270 -> (w - 1 - dy) to dx
        }
        return (if (mirrorH) w - 1 - mx else mx) to (if (mirrorV) h - 1 - my else my)
    }

    /** Normalised (0..1) native position -> normalised displayed position (continuous version of [toDisplay]). */
    fun toDisplayNormalized(nx: Float, ny: Float): Pair<Float, Float> {
        val mx = if (mirrorH) 1f - nx else nx
        val my = if (mirrorV) 1f - ny else ny
        return when (rotation) {
            Rotation.R0 -> mx to my
            Rotation.R90 -> (1f - my) to mx
            Rotation.R180 -> (1f - mx) to (1f - my)
            Rotation.R270 -> my to (1f - mx)
        }
    }

    /** Inverse of [toDisplayNormalized]. */
    fun toNativeNormalized(dx: Float, dy: Float): Pair<Float, Float> {
        val (mx, my) = when (rotation) {
            Rotation.R0 -> dx to dy
            Rotation.R90 -> dy to (1f - dx)
            Rotation.R180 -> (1f - dx) to (1f - dy)
            Rotation.R270 -> (1f - dy) to dx
        }
        return (if (mirrorH) 1f - mx else mx) to (if (mirrorV) 1f - my else my)
    }

    /** Re-expresses a normalised position given in this orientation's display space in [to]'s display space. */
    fun remapNormalized(nx: Float, ny: Float, to: Orientation): Pair<Float, Float> =
        toNativeNormalized(nx, ny).let { (x, y) -> to.toDisplayNormalized(x, y) }

    /** Re-expresses a displayed pixel of this orientation as the matching displayed pixel under [to] (native size [w] x [h]). */
    fun remapPixel(dx: Int, dy: Int, w: Int, h: Int, to: Orientation): Pair<Int, Int> =
        toNative(dx, dy, w, h).let { (x, y) -> to.toDisplay(x, y, w, h) }

    /** Returns the oriented copy of a native row-major [src] ([w] x [h]); the result is [displaySize] wide. */
    fun apply(src: IntArray, w: Int, h: Int): IntArray {
        if (isIdentity) return src
        val (dw, _) = displaySize(w, h)
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            val (dx, dy) = toDisplay(x, y, w, h)
            out[dy * dw + dx] = src[y * w + x]
        }
        return out
    }
}
