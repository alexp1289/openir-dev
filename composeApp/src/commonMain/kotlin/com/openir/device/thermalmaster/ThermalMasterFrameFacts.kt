package com.openir.device.thermalmaster

/**
 * Aggregate facts about one assembled frame, for diagnostics only: a fingerprint of the thermal words (equal fingerprints on
 * consecutive frames mean repeated pixel data), the raw min / max / mean, the two USB marker counters and what the driver knows
 * about the shutter, the sensor VTEMP and the NUC hold at that moment. No pixel values are kept.
 */
internal class FrameFacts(
    val hash: Int, val min: Int, val max: Int, val mean: Int,
    val cnt1: Int, val cnt3: Int,
    val shutterRaw: Int? = null, val vtemp: Int? = null, val nucRunning: Boolean = false,
) {
    val spread: Int get() = max - min
    fun stats() = "raw min=$min max=$max mean=$mean"
}

internal object FrameScan {
    /** One pass over [words] thermal words starting at byte [base] of [buf] (little-endian u16); the fingerprint samples every [HASH_STRIDE]th word. */
    fun scan(buf: ByteArray, base: Int, words: Int, cnt1: Int, cnt3: Int, shutterRaw: Int?, vtemp: Int?, nucRunning: Boolean): FrameFacts {
        var hash = -0x7ee3623b // FNV offset basis
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE; var sum = 0L
        for (i in 0 until words) {
            val v = (buf[base + 2 * i].toInt() and 0xFF) or ((buf[base + 2 * i + 1].toInt() and 0xFF) shl 8)
            if (v < lo) lo = v; if (v > hi) hi = v; sum += v
            if (i % HASH_STRIDE == 0) hash = (hash xor v) * 16777619
        }
        return FrameFacts(hash, lo, hi, if (words > 0) (sum / words).toInt() else 0, cnt1, cnt3, shutterRaw, vtemp, nucRunning)
    }

    const val HASH_STRIDE = 7
}

/**
 * Watches for the moment the camera's raw scale really changes after a gain command. The driver labels frames with the new gain
 * as soon as the command is sent, but the camera needs a while to recalibrate, and frames in between still carry the previous
 * scale (converted with the wrong formula they read as a wildly wrong temperature). Reports once per command: how many frames
 * and milliseconds passed before the frame mean jumped by more than [stepCounts], or that no jump was seen within [windowMs].
 * Pure logic with an injected clock; it never talks to the camera.
 */
internal class ThermalMasterGainTransition(private val nowMs: () -> Long, private val stepCounts: Int = STEP_COUNTS, private val windowMs: Long = WINDOW_MS, private val frozenFrames: Int = FROZEN_FRAMES) {
    private var active = false
    private var target = ""
    private var startedAt = 0L
    private var baseline: Int? = null
    private var frames = 0
    private var lastHash: Int? = null
    private var identical = 0

    /** [baselineMean] = mean raw of the last frame delivered before the command (null when none was seen yet). */
    fun onCommand(targetGain: String, baselineMean: Int?) {
        active = true; target = targetGain; startedAt = nowMs(); baseline = baselineMean; frames = 0; lastHash = null; identical = 0
    }

    val running: Boolean get() = active

    fun reset() { active = false; baseline = null; frames = 0; lastHash = null; identical = 0 }

    /** Feed every delivered frame's mean; returns a message once when the scale step (or the end of the window) is seen. */
    fun observe(mean: Int, serial: Long, hash: Int? = null): String? {
        if (!active) return null
        val elapsed = nowMs() - startedAt
        // The camera repeats one frame (its old scale) while it recalibrates; the first different frame after such a freeze is the new scale.
        var unfroze = false
        if (hash != null) {
            val same = lastHash == hash; lastHash = hash
            if (same) identical++ else { unfroze = identical >= frozenFrames; if (!unfroze) identical = 0 }
        }
        val base = baseline ?: run { baseline = mean; return null }
        if (kotlin.math.abs(mean - base) > stepCounts) {
            active = false
            return "Gain transition to $target: raw scale stepped (mean $base -> $mean, ${mean - base} counts) $frames frames / $elapsed ms after the command; those $frames frames carried the previous scale and kept the previous gain label${if (identical > 0) " (one frame repeated $identical times)" else ""} (frame serial $serial)"
        }
        if (unfroze) {
            active = false
            return "Gain transition to $target: the camera repeated one frame $identical times ($elapsed ms after the command) and then delivered the new scale (mean $base -> $mean, frame serial $serial); the repeated frames carried the previous scale and kept the previous gain label"
        }
        frames++
        if (elapsed > windowMs) {
            active = false
            return "Gain transition to $target: no raw-scale step of more than $stepCounts counts within ${windowMs / 1000} s (mean $base -> $mean over $frames frames); the scene may have been too similar in both gains, or the camera did not switch"
        }
        return null
    }

    companion object {
        const val STEP_COUNTS = 1000
        /** Longest time frames keep the previous gain label; the camera's recalibration freeze lasts about 1.9 s. */
        const val WINDOW_MS = 4_000L
        /** An automatic shutter cycle repeats one frame for at most ~19 frames; the gain recalibration freeze lasts ~44. Below this a repeat run is not taken for the end of a gain freeze. */
        const val FROZEN_FRAMES = 30
    }
}
