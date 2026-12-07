package com.openir.device.thermalmaster

import com.openir.device.FrameHardwareStatus
import com.openir.diag.LogLevel

/**
 * Turns the per-frame hardware status (decoded info line) into a small number of structured log events, so a captured log can be
 * audited afterwards: what the FFC countdown does and how fast, when the sun-protect flags change, whether the frame counter stalls
 * and whether the info-line layout is lost. Pure logic with an injected clock: it never logs, sends or reads anything itself; the
 * driver forwards [Event]s to `OpenIrLogger`. The hot path (25 Hz) therefore produces events only on changes, plus one heartbeat.
 */
internal class ThermalMasterStatusTrace(private val nowMs: () -> Long, private val heartbeatMs: Long = HEARTBEAT_MS) {
    class Event(val level: LogLevel, val message: String)

    private var validated = false
    private var lastCountdown: Int? = null
    private var lastCountdownAt = 0L
    private var countdownChanges = 0
    private var parkedSince: Long? = null
    private var parkedLogged = false
    private var sunProtect = false
    private var hardwareSunProtect = false
    private var lastCounter: Int? = null
    private var countdownSeen = false
    private var stalledFrames = 0
    private var stalledIdentical = 0
    private var stalledSince = 0L
    private var stalledShutter: Int? = null
    private var stalledLogged = false
    private var lastHash: Int? = null
    private var episodes = 0
    private var lastHeartbeat = 0L

    fun reset() {
        validated = false; lastCountdown = null; countdownChanges = 0; parkedSince = null; parkedLogged = false
        sunProtect = false; hardwareSunProtect = false; lastCounter = null; countdownSeen = false; stalledFrames = 0; stalledIdentical = 0; stalledLogged = false; lastHash = null; episodes = 0; lastHeartbeat = 0L
    }

    /**
     * [hw] is null while the info-line layout is unvalidated. [frameHash] is a cheap fingerprint of the frame's pixel data and
     * [shutterRaw] the latest shutter-state byte the driver knows (0 closed, 1 open); both only enrich the stall report.
     */
    fun observe(hw: FrameHardwareStatus?, frameHash: Int? = null, shutterRaw: Int? = null): List<Event> {
        val out = ArrayList<Event>(2)
        val now = nowMs()
        if (hw == null) {
            if (validated) { validated = false; out += Event(LogLevel.WARN, "Info line lost validation (frame counter moved implausibly, or stood still for ${ThermalMasterInfoLine.MAX_STALL_FRAMES} frames); the timed NUC hold applies until it validates again"); lastCounter = null; endStall(out) }
            return out
        }
        if (!validated) { validated = true; lastHeartbeat = now }
        countdown(hw.ffcCountdown, now, out)
        if (hw.sunProtect != sunProtect) { sunProtect = hw.sunProtect; out += Event(if (sunProtect) LogLevel.WARN else LogLevel.INFO, "Sun-protect flag (info line byte ${ThermalMasterInfoLine.SUN_PROTECT}) ${if (sunProtect) "SET" else "cleared"}") }
        if (hw.hardwareSunProtect != hardwareSunProtect) { hardwareSunProtect = hw.hardwareSunProtect; out += Event(if (hardwareSunProtect) LogLevel.WARN else LogLevel.INFO, "Hardware sun-protect flag (info line byte ${ThermalMasterInfoLine.HARDWARE_SUN_PROTECT}) ${if (hardwareSunProtect) "SET" else "cleared"}") }
        counter(hw.frameCounter, frameHash, shutterRaw, out)
        if (now - lastHeartbeat >= heartbeatMs) {
            lastHeartbeat = now
            out += Event(LogLevel.INFO, "Info line heartbeat: counter=${hw.frameCounter} countdown=${hw.ffcCountdown} sunProtect=${hw.sunProtect} hardwareSunProtect=${hw.hardwareSunProtect} phase=${hw.nucPhase} countdownChanges=$countdownChanges")
        }
        return out
    }

    private fun countdown(value: Int?, now: Long, out: MutableList<Event>) {
        if (value == null) return
        val previous = lastCountdown
        if (previous == null && !countdownSeen) {
            countdownSeen = true
            out += Event(LogLevel.INFO, "FFC countdown first reading: $value (info line byte ${ThermalMasterInfoLine.FFC_COUNTDOWN}; unit unconfirmed)")
        } else if (previous != null && value != previous) {
            val dt = now - lastCountdownAt
            countdownChanges++
            val detail = when {
                value > previous -> "INCREASED (cycle finished / reload?)"
                value == 0 -> "reached 0"
                else -> "decreased by ${previous - value}"
            }
            // The first changes are all logged (they reveal the unit and tick rate); later ones only when they are not a plain decrease.
            if (countdownChanges <= EARLY_CHANGES || value >= previous || value <= ThermalMasterInfoLine.IMMINENT_TICKS) {
                out += Event(LogLevel.INFO, "FFC countdown $previous -> $value ($detail) after $dt ms [change #$countdownChanges]")
            }
            lastCountdownAt = now
        }
        lastCountdown = value
        if (previous == null) lastCountdownAt = now
        if (value == 0) {
            if (parkedSince == null) parkedSince = now
            if (!parkedLogged && now - (parkedSince ?: now) >= PARKED_MS) { parkedLogged = true; out += Event(LogLevel.INFO, "FFC countdown has been parked at 0 for ${PARKED_MS / 1000} s (no automatic cycle scheduled, or this firmware does not use byte ${ThermalMasterInfoLine.FFC_COUNTDOWN} as a countdown; judge by the stall reports and shutter-state transitions instead)") }
        } else { parkedSince = null; parkedLogged = false }
    }

    private fun counter(value: Int?, hash: Int?, shutterRaw: Int?, out: MutableList<Event>) {
        if (value == null) return
        val previous = lastCounter
        lastCounter = value
        val previousHash = lastHash; lastHash = hash
        if (previous == null) return
        if (value == previous) {
            if (stalledFrames == 0) { stalledSince = nowMs(); stalledShutter = shutterRaw; stalledIdentical = 0 }
            stalledFrames++
            if (hash != null && hash == previousHash) stalledIdentical++
            if (stalledFrames == STALL_FRAMES && !stalledLogged) { stalledLogged = true; out += Event(LogLevel.INFO, "Info-line frame counter is standing still at $value (a camera shutter cycle repeats it for about a second); the layout stays validated") }
        } else endStall(out, value)
    }

    /** Closes a counter-stall episode with one summary line (length, whether the pixel data repeated, shutter state when it began). */
    private fun endStall(out: MutableList<Event>, resumedAt: Int? = null) {
        if (stalledFrames >= STALL_FRAMES) {
            episodes++
            out += Event(LogLevel.INFO, "Frame-counter stall #$episodes ended: $stalledFrames frames / ${nowMs() - stalledSince} ms, pixel data identical to the previous frame in $stalledIdentical of $stalledFrames, shutter state when it began=${stalledShutter ?: "unknown"} (0 closed, 1 open)${resumedAt?.let { ", counter resumed at $it" } ?: ""}")
        }
        stalledFrames = 0; stalledIdentical = 0; stalledLogged = false
    }

    companion object {
        const val HEARTBEAT_MS = 30_000L
        const val EARLY_CHANGES = 12
        const val PARKED_MS = 60_000L
        const val STALL_FRAMES = 5
    }
}
