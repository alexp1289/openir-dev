package com.openir.device.thermalmaster

import com.openir.device.FrameHardwareStatus
import com.openir.device.NucPhase

/**
 * Decoder for the per-frame "info line" the camera writes into the two metadata rows (rows `h` and `h+1`) next to the thermal
 * matrix. Offsets are byte positions from the start of the first metadata row.
 *
 * The byte offsets were taken from the public behaviour of the vendor app; the byte order of the 16-bit fields was not
 * confirmed. The decoder therefore **validates itself at run time**: it only reports status once the frame counter has advanced
 * by a plausible step on consecutive frames in one of the two byte orders (which also fixes the byte order for every other field).
 * Until then, and whenever the counter stops making sense, [decode] returns null and the driver falls back to its timed hold.
 * Never touches pixel data; measurements keep reading the raw matrix.
 */
internal class ThermalMasterInfoLine(
    private val countdownOffset: Int = FFC_COUNTDOWN,
    private val counterOffset: Int = FRAME_COUNTER,
    private val sunProtectOffset: Int = SUN_PROTECT,
    private val hardwareSunProtectOffset: Int = HARDWARE_SUN_PROTECT,
    /** Countdown value at or below which the shutter is "imminent" (camera ticks; the unit is confirmed on hardware via the logged dump). */
    private val imminentTicks: Int = IMMINENT_TICKS,
) {
    private enum class Order { LITTLE, BIG }

    private var order: Order? = null
    private var lastLittle = -1
    private var lastBig = -1
    private var goodLittle = 0
    private var goodBig = 0
    private var bad = 0
    private var stalled = 0
    private var previousCountdown: Int? = null

    /** True once the layout has been validated against the frame counter. */
    val validated: Boolean get() = order != null

    /** Human-readable byte order for the diagnostic export. */
    val byteOrderLabel: String get() = when (order) { Order.LITTLE -> "little-endian (validated by frame counter)"; Order.BIG -> "big-endian (validated by frame counter)"; null -> "unvalidated (frame counter not yet progressing)" }

    /** Forget everything learned (new session / stream restart). */
    fun reset() { order = null; lastLittle = -1; lastBig = -1; goodLittle = 0; goodBig = 0; bad = 0; stalled = 0; previousCountdown = null }

    /**
     * Decodes the info line of one frame ([buf] holds it from [start], at least [REQUIRED_BYTES] long), or returns null while the
     * layout is unvalidated. [FrameHardwareStatus.nucPhase] is IMMINENT when the countdown is within [imminentTicks].
     */
    fun decode(buf: ByteArray, start: Int): FrameHardwareStatus? {
        if (start < 0 || start + REQUIRED_BYTES > buf.size) return null
        learn(buf, start)
        val o = order ?: return null
        val counter = u16(buf, start + counterOffset, o)
        val countdown = buf[start + countdownOffset].toInt() and 0xFF // a single byte (the vendor parser reads exactly one)
        val previous = previousCountdown; previousCountdown = countdown
        // A countdown parked at 0 means "no cycle scheduled", so only 1..imminentTicks counts as "shutter is next".
        val imminent = countdown in 1..imminentTicks && (previous == null || countdown <= previous)
        return FrameHardwareStatus(
            frameCounter = counter, ffcCountdown = countdown,
            sunProtect = buf[start + sunProtectOffset].toInt() != 0,
            hardwareSunProtect = buf[start + hardwareSunProtectOffset].toInt() != 0,
            nucPhase = if (imminent) NucPhase.IMMINENT else NucPhase.IDLE,
        )
    }

    private fun learn(buf: ByteArray, start: Int) {
        val l = u16(buf, start + counterOffset, Order.LITTLE); val b = u16(buf, start + counterOffset, Order.BIG)
        val stepL = lastLittle >= 0 && plausible(l, lastLittle); val stepB = lastBig >= 0 && plausible(b, lastBig)
        val previousLittle = lastLittle; val previousBig = lastBig
        lastLittle = l; lastBig = b
        goodLittle = if (stepL) goodLittle + 1 else 0
        goodBig = if (stepB) goodBig + 1 else 0
        val current = order
        if (current == null) {
            // Exactly one byte order may validate; a frozen counter (all steps zero) validates neither.
            if (goodLittle >= VALIDATE_FRAMES && goodBig < VALIDATE_FRAMES) order = Order.LITTLE
            else if (goodBig >= VALIDATE_FRAMES && goodLittle < VALIDATE_FRAMES) order = Order.BIG
        } else {
            val now = if (current == Order.LITTLE) l else b
            val before = if (current == Order.LITTLE) previousLittle else previousBig
            val ok = if (current == Order.LITTLE) stepL else stepB
            // A counter that simply stands still is not a broken layout: a P3 repeats its counter for about a second (about 21 frames)
            // around its automatic shutter cycle, every 10-20 s. Only a counter that moves implausibly, or stands still for
            // MAX_STALL_FRAMES, invalidates the layout.
            val standing = before >= 0 && now == before
            stalled = if (standing) stalled + 1 else 0
            bad = if (ok || standing) 0 else bad + 1
            if (bad >= INVALIDATE_FRAMES || stalled >= MAX_STALL_FRAMES) { reset(); lastLittle = l; lastBig = b }
        }
    }

    /** A counter step of 1..[MAX_STEP] (allowing dropped frames), modulo 16 bits. */
    private fun plausible(now: Int, before: Int) = ((now - before) and 0xFFFF) in 1..MAX_STEP

    private fun u16(b: ByteArray, o: Int, order: Order): Int {
        val lo = b[o].toInt() and 0xFF; val hi = b[o + 1].toInt() and 0xFF
        return if (order == Order.LITTLE) lo or (hi shl 8) else hi or (lo shl 8)
    }

    companion object {
        const val FFC_COUNTDOWN = 42
        const val SUN_PROTECT = 82
        const val FRAME_COUNTER = 128
        const val HARDWARE_SUN_PROTECT = 138
        /** Highest byte the decoder reads, +1 (the sun-protect flag at 138 is the last one). */
        const val REQUIRED_BYTES = 140
        const val IMMINENT_TICKS = 1
        const val VALIDATE_FRAMES = 4
        const val INVALIDATE_FRAMES = 5
        const val MAX_STEP = 4
        /** A validated counter that does not move for this many frames (10 s at 25 Hz) is no longer trusted. */
        const val MAX_STALL_FRAMES = 250
    }
}
