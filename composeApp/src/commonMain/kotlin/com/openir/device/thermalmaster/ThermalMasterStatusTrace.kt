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
    private var stalledFrames = 0
    private var stalledLogged = false
    private var lastHeartbeat = 0L

    fun reset() {
        validated = false; lastCountdown = null; countdownChanges = 0; parkedSince = null; parkedLogged = false
        sunProtect = false; hardwareSunProtect = false; lastCounter = null; stalledFrames = 0; stalledLogged = false; lastHeartbeat = 0L
    }

    /** [hw] is null while the info-line layout is unvalidated. */
    fun observe(hw: FrameHardwareStatus?): List<Event> {
        val out = ArrayList<Event>(2)
        val now = nowMs()
        if (hw == null) {
            if (validated) { validated = false; out += Event(LogLevel.WARN, "Info line lost validation (frame counter no longer advances plausibly); the timed NUC hold applies until it validates again") ; lastCountdown = null; lastCounter = null }
            return out
        }
        if (!validated) { validated = true; lastHeartbeat = now }
        countdown(hw.ffcCountdown, now, out)
        if (hw.sunProtect != sunProtect) { sunProtect = hw.sunProtect; out += Event(if (sunProtect) LogLevel.WARN else LogLevel.INFO, "Sun-protect flag (info line byte ${ThermalMasterInfoLine.SUN_PROTECT}) ${if (sunProtect) "SET" else "cleared"}") }
        if (hw.hardwareSunProtect != hardwareSunProtect) { hardwareSunProtect = hw.hardwareSunProtect; out += Event(if (hardwareSunProtect) LogLevel.WARN else LogLevel.INFO, "Hardware sun-protect flag (info line byte ${ThermalMasterInfoLine.HARDWARE_SUN_PROTECT}) ${if (hardwareSunProtect) "SET" else "cleared"}") }
        counter(hw.frameCounter, out)
        if (now - lastHeartbeat >= heartbeatMs) {
            lastHeartbeat = now
            out += Event(LogLevel.INFO, "Info line heartbeat: counter=${hw.frameCounter} countdown=${hw.ffcCountdown} sunProtect=${hw.sunProtect} hardwareSunProtect=${hw.hardwareSunProtect} phase=${hw.nucPhase} countdownChanges=$countdownChanges")
        }
        return out
    }

    private fun countdown(value: Int?, now: Long, out: MutableList<Event>) {
        if (value == null) return
        val previous = lastCountdown
        if (previous == null) {
            out += Event(LogLevel.INFO, "FFC countdown first reading: $value (info line byte ${ThermalMasterInfoLine.FFC_COUNTDOWN}; unit unconfirmed)")
        } else if (value != previous) {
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
            if (!parkedLogged && now - (parkedSince ?: now) >= PARKED_MS) { parkedLogged = true; out += Event(LogLevel.INFO, "FFC countdown has been parked at 0 for ${PARKED_MS / 1000} s (no automatic cycle scheduled, or the field is not a countdown)") }
        } else { parkedSince = null; parkedLogged = false }
    }

    private fun counter(value: Int?, out: MutableList<Event>) {
        if (value == null) return
        val previous = lastCounter
        lastCounter = value
        if (previous == null) return
        if (value == previous) {
            if (++stalledFrames == STALL_FRAMES && !stalledLogged) { stalledLogged = true; out += Event(LogLevel.WARN, "Info-line frame counter has not advanced for $STALL_FRAMES frames (stuck at $value)") }
        } else { stalledFrames = 0; stalledLogged = false }
    }

    companion object {
        const val HEARTBEAT_MS = 30_000L
        const val EARLY_CHANGES = 12
        const val PARKED_MS = 60_000L
        const val STALL_FRAMES = 5
    }
}
