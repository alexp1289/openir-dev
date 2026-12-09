package com.openir.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Focus aid (pure logic, deliberately UNWIRED): a per-frame edge-sharpness score over a centre ROI of the native raw
 * matrix, plus a small state machine that turns the score stream into INACTIVE / RED / GREEN for a HUD dot.
 *
 * Camera-agnostic: it only sees a raw matrix and its width / height (taken from the active profile by the caller), never
 * a camera model, VID/PID or sensor size. Clean-room: a textbook gradient-magnitude focus measure written from scratch;
 * nothing here derives from vendor software or `_reference/`.
 *
 * The dot cannot know where focus is (no position sensor). It only says whether the current sharpness is close to the
 * best sharpness seen recently, so it is a hint that needs one sweep through focus, not an absolute focus measurement.
 */

/** HUD dot state. [INACTIVE] = no usable scene (flat / low contrast / no frames), [RED] = soft or overshot, [GREEN] = near the recent peak. */
enum class FocusState { INACTIVE, RED, GREEN }

/** One frame's measurement. [score] is only meaningful when [valid]; [contrast] is the robust ROI spread (p95 - p5) in raw counts. */
class FocusReading(val score: Double, val contrast: Int, val valid: Boolean) {
    companion object { val INVALID = FocusReading(0.0, 0, false) }
}

/**
 * Scores sharpness inside a centred ROI (`roiFraction` of width and height, sampled every 2nd pixel in each axis).
 *
 * `score = max(0, meanGradientMagnitude - noiseFloor) / contrast`, where the gradient is the central difference of the
 * raw counts and `contrast = p95 - p5` of the ROI samples. Dividing by contrast keeps the score comparable when the
 * scene warms up or the gain mode / span changes, and using percentiles keeps one hot or dead pixel from setting it.
 * Each gradient magnitude is clipped at [GRADIENT_CLIP] x contrast: a real edge cannot exceed ~1.42 x contrast, so only
 * outliers (a hot pixel, a specular reflection) are clipped and cannot dominate the mean.
 *
 * A frame whose contrast is below [minContrast] raw counts is reported invalid (flat scene: nothing to focus on).
 * Instances reuse one sample buffer, so [measure] allocates nothing once warmed up; use one scorer per consumer, not
 * across threads. [measure] only reads the matrix.
 */
class FocusScorer(
    private val roiFraction: Double = 0.4,
    private val minContrast: Int = 40,
    private val noiseFloor: Double = 0.0,
) {
    init {
        require(roiFraction in 0.05..1.0) { "roiFraction must be in 0.05..1.0" }
        require(minContrast >= 1) { "minContrast must be >= 1" }
        require(noiseFloor >= 0.0) { "noiseFloor must be >= 0" }
    }

    private var samples = IntArray(0)
    private var mags = FloatArray(0)

    companion object { const val GRADIENT_CLIP = 2.0 }

    fun measure(raw: IntArray, width: Int, height: Int): FocusReading {
        if (width < 5 || height < 5 || raw.size < width * height) return FocusReading.INVALID
        // ROI is kept at least 1 px inside the border so the central difference never leaves the matrix.
        val rw = (width * roiFraction).toInt().coerceIn(4, width - 2)
        val rh = (height * roiFraction).toInt().coerceIn(4, height - 2)
        val x0 = ((width - rw) / 2).coerceAtLeast(1)
        val y0 = ((height - rh) / 2).coerceAtLeast(1)
        val x1 = min(x0 + rw, width - 1) // exclusive
        val y1 = min(y0 + rh, height - 1)
        val nx = (x1 - x0 + 1) / 2
        val ny = (y1 - y0 + 1) / 2
        val cap = nx * ny
        if (cap < 4) return FocusReading.INVALID
        if (samples.size < cap) { samples = IntArray(cap); mags = FloatArray(cap) }

        var n = 0
        var y = y0
        while (y < y1) {
            val row = y * width
            var x = x0
            while (x < x1) {
                val i = row + x
                val gx = raw[i + 1] - raw[i - 1]
                val gy = raw[i + width] - raw[i - width]
                mags[n] = sqrt((gx.toLong() * gx + gy.toLong() * gy).toDouble()).toFloat()
                samples[n++] = raw[i]
                x += 2
            }
            y += 2
        }
        samples.sort(0, n)
        val p5 = samples[(n * 0.05).toInt()]
        val p95 = samples[min(n - 1, (n * 0.95).toInt())]
        val contrast = p95 - p5
        if (contrast < minContrast) return FocusReading(0.0, contrast, false)
        val clip = GRADIENT_CLIP * contrast
        var gradSum = 0.0
        for (j in 0 until n) gradSum += min(mags[j].toDouble(), clip)
        val score = max(0.0, gradSum / n - noiseFloor) / contrast
        return FocusReading(score, contrast, true)
    }
}

/** Tunables for [FocusTracker]. Defaults are starting points to be tuned on real hardware recordings, not measured values. */
class FocusConfig(
    /** EMA weight of the newest score (0.4 ~ a 3-frame average, ~120 ms at 25 Hz). */
    val smoothing: Double = 0.4,
    /** The held peak halves every this many ms, so a stale peak from an old scene fades. */
    val peakHalfLifeMs: Long = 5_000,
    /** GREEN when smoothed / peak >= this. */
    val greenEnter: Double = 0.92,
    /** Once GREEN, stay until smoothed / peak < this (hysteresis). */
    val greenExit: Double = 0.85,
    /** Consecutive frames that must disagree with the current state before it changes. */
    val confirmFrames: Int = 3,
    /** Valid frames after a (re)start during which the dot stays RED, so the very first frame is not trivially "the peak". */
    val warmupFrames: Int = 8,
    /** Contrast changing by more than this factor between consecutive frames (either way) is a scene change: restart the peak. */
    val sceneChangeRatio: Double = 2.0,
    /** Continuous invalid time after which the peak is forgotten (shorter gaps hold it). */
    val invalidResetMs: Long = 2_000,
) {
    init {
        require(smoothing > 0.0 && smoothing <= 1.0) { "smoothing must be in (0, 1]" }
        require(peakHalfLifeMs > 0) { "peakHalfLifeMs must be > 0" }
        require(greenExit < greenEnter && greenEnter <= 1.0 && greenExit > 0.0) { "need 0 < greenExit < greenEnter <= 1" }
        require(confirmFrames >= 1 && warmupFrames >= 0) { "confirmFrames >= 1 and warmupFrames >= 0" }
        require(sceneChangeRatio > 1.0) { "sceneChangeRatio must be > 1" }
        require(invalidResetMs >= 0) { "invalidResetMs must be >= 0" }
    }
}

/**
 * Turns [FocusReading]s into a [FocusState]. A rolling, time-decayed peak of the smoothed score is the reference:
 * sweeping through focus gives RED -> GREEN (new peaks) -> RED (score falls below the held peak) -> GREEN (back near it).
 *
 * The caller owns time ([update] takes `nowMs`, so tests and replays are deterministic) and must call [reset] on a camera
 * change, NUC shutter event or gain change. Not thread-safe; one tracker per consumer.
 */
class FocusTracker(private val cfg: FocusConfig = FocusConfig()) {
    var state: FocusState = FocusState.INACTIVE
        private set

    /** smoothed / peak of the last valid frame (1.0 = at the peak); 0 until a valid frame arrives. */
    var ratio: Double = 0.0
        private set

    private var smoothed = 0.0
    private var peak = 0.0
    private var prevContrast = 0
    private var lastMs = 0L
    private var validFrames = 0
    private var pending = 0
    private var invalidSince = -1L

    fun reset() {
        state = FocusState.INACTIVE; ratio = 0.0
        smoothed = 0.0; peak = 0.0; prevContrast = 0; lastMs = 0L
        validFrames = 0; pending = 0; invalidSince = -1L
    }

    fun update(reading: FocusReading, nowMs: Long): FocusState {
        if (!reading.valid) {
            if (invalidSince < 0) invalidSince = nowMs
            if (nowMs - invalidSince >= cfg.invalidResetMs) { reset(); invalidSince = nowMs }
            lastMs = nowMs // hold (do not decay) the peak across a short invalid gap
            state = FocusState.INACTIVE; pending = 0
            return state
        }
        invalidSince = -1L
        if (state == FocusState.INACTIVE) { state = FocusState.RED; pending = 0 }

        val sceneChanged = prevContrast > 0 && run {
            val r = reading.contrast.toDouble() / prevContrast
            r > cfg.sceneChangeRatio || r < 1.0 / cfg.sceneChangeRatio
        }
        if (validFrames == 0 || sceneChanged) {
            smoothed = reading.score; peak = reading.score
            validFrames = 0; pending = 0
            state = FocusState.RED
        } else {
            smoothed += cfg.smoothing * (reading.score - smoothed)
            val dt = max(0L, nowMs - lastMs)
            peak *= 0.5.pow(dt.toDouble() / cfg.peakHalfLifeMs)
            if (smoothed > peak) peak = smoothed
        }
        prevContrast = reading.contrast
        lastMs = nowMs
        validFrames++
        ratio = if (peak > 0.0) smoothed / peak else 0.0

        if (validFrames <= cfg.warmupFrames) return state
        val wantGreen = ratio >= if (state == FocusState.GREEN) cfg.greenExit else cfg.greenEnter
        val desired = if (wantGreen) FocusState.GREEN else FocusState.RED
        if (desired == state) pending = 0
        else if (++pending >= cfg.confirmFrames) { state = desired; pending = 0 }
        return state
    }
}
