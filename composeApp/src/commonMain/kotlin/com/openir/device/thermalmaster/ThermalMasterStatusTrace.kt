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
    private var stalledLogged = false
    private var lastFacts: FrameFacts? = null
    private var stallFirst: FrameFacts? = null
    private var stallLast: FrameFacts? = null
    private var stallStartFacts: FrameFacts? = null
    private var stallFlat = 0
    private var stallSpreadMin = Int.MAX_VALUE
    private var stallSpreadMax = Int.MIN_VALUE
    private var previousStallStartedAt: Long? = null
    private var previousStallVtemp: Int? = null
    private var stallShutterSamples = ArrayList<Pair<Long, Int>>()
    private var episodes = 0
    private var lastStallEndedAt: Long? = null
    private var lastHeartbeat = 0L

    fun reset() {
        validated = false; lastCountdown = null; countdownChanges = 0; parkedSince = null; parkedLogged = false
        sunProtect = false; hardwareSunProtect = false; lastCounter = null; countdownSeen = false; stalledFrames = 0; stalledIdentical = 0; stalledLogged = false; lastFacts = null; stallFirst = null; stallLast = null; stallStartFacts = null; stallFlat = 0; stallSpreadMin = Int.MAX_VALUE; stallSpreadMax = Int.MIN_VALUE; previousStallStartedAt = null; previousStallVtemp = null; stallShutterSamples = ArrayList(); episodes = 0; lastStallEndedAt = null; lastHeartbeat = 0L
    }

    /** True while the info-line counter has stood still for at least [STALL_POLL_FRAMES] frames: the driver may poll the shutter state faster meanwhile. */
    /** Milliseconds since the last reported counter stall ended (null when none yet). */
    fun msSinceStallEnd(): Long? = lastStallEndedAt?.let { nowMs() - it }

    val stalling: Boolean get() = stalledFrames >= STALL_POLL_FRAMES

    /** A shutter-state sample (0 closed, 1 open) taken while a stall runs; it ends up in the stall summary as a timeline. */
    fun onShutterSample(raw: Int) { if (stalledFrames > 0) stallShutterSamples.add((nowMs() - stalledSince) to raw) }

    /**
     * [hw] is null while the info-line layout is unvalidated. [facts] holds the frame's aggregate facts (fingerprint, raw statistics,
     * marker counters, shutter / VTEMP / NUC context); it only enriches the stall report.
     */
    fun observe(hw: FrameHardwareStatus?, facts: FrameFacts? = null): List<Event> {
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
        counter(hw.frameCounter, facts, out)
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

    private fun counter(value: Int?, facts: FrameFacts?, out: MutableList<Event>) {
        if (value == null) return
        val previous = lastCounter
        lastCounter = value
        val previousFacts = lastFacts; lastFacts = facts
        if (previous == null) return
        if (value == previous) {
            if (stalledFrames == 0) {
                stalledSince = nowMs(); stalledIdentical = 0; stallFlat = 0; stallSpreadMin = Int.MAX_VALUE; stallSpreadMax = Int.MIN_VALUE
                stallFirst = null; stallStartFacts = previousFacts; stallShutterSamples = ArrayList()
            }
            stalledFrames++
            if (facts != null) {
                if (stallFirst == null) stallFirst = facts
                stallLast = facts
                if (previousFacts != null && facts.hash == previousFacts.hash) stalledIdentical++
                if (facts.spread < FLAT_SPREAD) stallFlat++
                if (facts.spread < stallSpreadMin) stallSpreadMin = facts.spread
                if (facts.spread > stallSpreadMax) stallSpreadMax = facts.spread
            }
            if (stalledFrames == STALL_FRAMES && !stalledLogged) { stalledLogged = true; out += Event(LogLevel.INFO, "Info-line frame counter is standing still at $value (a camera shutter cycle repeats it for about a second); the layout stays validated") }
        } else endStall(out, value)
    }

    /** Closes a counter-stall episode with one summary line: length, pixel repeats and flatness, marker counters, timing, VTEMP and shutter timeline. */
    private fun endStall(out: MutableList<Event>, resumedAt: Int? = null) {
        if (stalledFrames >= STALL_FRAMES) {
            episodes++
            val begin = stallStartFacts; val first = stallFirst; val last = stallLast
            val parts = ArrayList<String>()
            parts += "$stalledFrames frames / ${nowMs() - stalledSince} ms"
            parts += "pixel data identical to the previous frame in $stalledIdentical of $stalledFrames"
            if (first != null && last != null) {
                parts += "raw spread (max-min) $stallSpreadMin..$stallSpreadMax, $stallFlat frames flat (spread < $FLAT_SPREAD)"
                parts += "first stalled frame ${first.stats()}, last ${last.stats()}"
                begin?.let { parts += "frame before the stall ${it.stats()}" }
                if (begin != null && last.cnt1 != begin.cnt1) parts += "USB marker cnt1 ${begin.cnt1} -> ${last.cnt1} (advanced ${last.cnt1 - begin.cnt1} over $stalledFrames frames), cnt3 ${begin.cnt3} -> ${last.cnt3}"
                else if (begin != null) parts += "USB marker cnt1 stayed at ${begin.cnt1} (the marker counter stood still too), cnt3 ${begin.cnt3} -> ${last.cnt3}"
                parts += "NUC hold at start=${begin?.nucRunning ?: "n/a"} at end=${last.nucRunning}"
                val vt = last.vtemp
                parts += "VTEMP raw=${vt ?: "n/a"}" + (if (vt != null && previousStallVtemp != null) " (${vt - previousStallVtemp!!} since the previous stall)" else "")
                previousStallVtemp = vt ?: previousStallVtemp
            }
            parts += "since the previous stall began: ${previousStallStartedAt?.let { "${stalledSince - it} ms" } ?: "n/a (first)"}"
            previousStallStartedAt = stalledSince
            parts += if (stallShutterSamples.isEmpty()) "shutter state when it began=${begin?.shutterRaw ?: "unknown"} (0 closed, 1 open; no fast polls)" else "shutter timeline [ms after the stall began: state] " + stallShutterSamples.joinToString(" ") { "+${it.first}:${it.second}" }
            out += Event(LogLevel.INFO, "Frame-counter stall #$episodes ended: " + parts.joinToString("; ") + (resumedAt?.let { "; counter resumed at $it" } ?: ""))
        }
        if (stalledFrames >= STALL_FRAMES) lastStallEndedAt = nowMs()
        stalledFrames = 0; stalledIdentical = 0; stalledLogged = false
    }

    companion object {
        const val HEARTBEAT_MS = 30_000L
        const val EARLY_CHANGES = 12
        const val PARKED_MS = 60_000L
        const val STALL_FRAMES = 5
        /** The driver polls the shutter state faster once the counter has stood still this long. */
        const val STALL_POLL_FRAMES = 3
        /** A frame whose raw max-min is below this many counts counts as flat (a closed shutter shows an almost uniform image). */
        const val FLAT_SPREAD = 64
    }
}
