package com.openir.device.thermalmaster

import com.openir.device.FrameHardwareStatus
import com.openir.device.NucPhase
import com.openir.device.ShutterState

/**
 * Decides, frame by frame, whether the last genuine frame must be held because the mechanical shutter is calibrating.
 *
 * The decision follows the camera: a hold starts when the user triggers the shutter, when the camera's own countdown elapses,
 * or when a partial frame shows the shutter just moved; it ends once the camera reports the shutter open again (after it was seen
 * closed) and at least one frame was discarded, so the partial post-shutter frame never reaches the screen. If the shutter state
 * cannot be read, the nominal [fallbackHoldMs] applies, and [timeoutMs] is an absolute safety net so a confused camera can
 * never freeze the picture. Pure logic with an injected clock: no I/O, fully unit-testable.
 */
internal class ThermalMasterNucTracker(
    private val nowMs: () -> Long,
    private val fallbackHoldMs: Long = ThermalMasterProtocol.NUC_HOLD_MS,
    private val timeoutMs: Long = ThermalMasterProtocol.NUC_HOLD_TIMEOUT_MS,
    private val pollIntervalMs: Long = ThermalMasterProtocol.NUC_POLL_INTERVAL_MS,
) {
    @Volatile var phase: NucPhase = NucPhase.IDLE; private set
    /** Why the last hold started / ended (for the diagnostic log). */
    @Volatile var lastReason: String = ""; private set

    @Volatile private var userRequested = false
    private var startedAt = 0L
    private var lastPollAt: Long? = null
    private var discarded = 0
    private var closedSeen = false
    private var shutterKnown = false
    private var shutterOpen = false
    private var polls = 0
    /** True when the shutter was read closed at least once during the current / last hold. */
    val sawClosed: Boolean get() = closedSeen
    /** Shutter-state polls taken during the current / last hold. */
    val pollCount: Int get() = polls
    private var previousCountdown: Int? = null

    /** Called from any thread when the user triggers a shutter cycle. */
    fun requestUserCycle() { userRequested = true }

    /** Forget a running hold (new session / stream restart). */
    fun reset() { phase = NucPhase.IDLE; userRequested = false; previousCountdown = null }

    /** Feeds the camera-reported status of the frame just assembled ([status] is null while the info line is unvalidated). */
    fun onFrame(status: FrameHardwareStatus?, resynced: Boolean) {
        if (phase == NucPhase.RUNNING) return
        val countdown = status?.ffcCountdown
        val previous = previousCountdown; previousCountdown = countdown
        val elapsed = previous != null && previous in 1..ThermalMasterInfoLine.IMMINENT_TICKS && countdown != null && (countdown == 0 || countdown > previous)
        when {
            userRequested -> begin("user requested shutter cycle")
            resynced -> begin("partial frame after shutter movement")
            elapsed -> begin("camera countdown elapsed")
            else -> phase = status?.nucPhase ?: NucPhase.IDLE
        }
    }

    /** True when the shutter state should be polled now (rate limited). */
    fun needsShutterPoll(): Boolean = phase == NucPhase.RUNNING && lastPollAt.let { it == null || nowMs() - it >= pollIntervalMs }

    /** Result of a shutter-state poll; null when the read failed or the camera answered "unknown". */
    fun onShutterState(state: ShutterState?) {
        lastPollAt = nowMs(); polls++
        when (state) {
            ShutterState.CLOSED -> { shutterKnown = true; shutterOpen = false; closedSeen = true }
            ShutterState.OPEN -> { shutterKnown = true; shutterOpen = true }
            else -> shutterKnown = false
        }
    }

    /** Call while [phase] is RUNNING: true = discard this frame, false = the cycle is over and this frame is genuine. */
    fun holdFrame(): Boolean {
        val elapsed = nowMs() - startedAt
        val release = when {
            elapsed >= timeoutMs -> "safety timeout after $elapsed ms"
            discarded < 1 -> null
            shutterKnown && shutterOpen && (closedSeen || elapsed >= fallbackHoldMs) -> "shutter reported open after $elapsed ms"
            !shutterKnown && elapsed >= fallbackHoldMs -> "shutter state unavailable, nominal hold of $fallbackHoldMs ms elapsed"
            else -> null
        }
        if (release != null) { lastReason = release; phase = NucPhase.IDLE; return false }
        discarded++
        return true
    }

    private fun begin(reason: String) {
        userRequested = false; previousCountdown = null; phase = NucPhase.RUNNING; startedAt = nowMs(); lastPollAt = null
        discarded = 0; closedSeen = false; shutterKnown = false; shutterOpen = false; polls = 0; lastReason = reason
    }
}
