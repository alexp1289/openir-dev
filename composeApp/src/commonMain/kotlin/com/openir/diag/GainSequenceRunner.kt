package com.openir.diag

/**
 * Drives one subject through [GainSequence.PLAN] (High -> Low -> High -> Low, [GainSequence.STEP_SECONDS] each) without the user toggling gain.
 * Pure, clock-injected bookkeeping: it never talks to a camera. [tick] only tells the caller what to do next (switch gain, finish, abort);
 * the caller performs that through the existing capability-gated gain path, so no new camera command exists.
 *
 * Each step is timed from the moment its gain command is sent (same as the manual flow), so the switch freeze / quiet window is inside the
 * 90 s and is accounted for by the step statistics (otherGainFrames, nucFrames, samples=INCOMPLETE), not hidden by extra waiting.
 */
internal class GainSequenceRunner(
    private val plan: List<Boolean> = GainSequence.PLAN,
    private val stepMs: Long = GainSequence.STEP_SECONDS * 1000L,
    private val notLiveGraceMs: Long = NOT_LIVE_GRACE_MS,
    private val abortArmDelayMs: Long = ABORT_ARM_DELAY_MS,
    private val abortConfirmWindowMs: Long = ABORT_CONFIRM_WINDOW_MS,
) {
    enum class Phase { IDLE, RUNNING, COMPLETE, ABORTED }

    /** What the caller must do after a [tick]. */
    sealed interface Event {
        data object None : Event
        /** Close the current step and start step [stepNumber] with [high] gain. */
        data class Advance(val stepNumber: Int, val high: Boolean) : Event
        /** The last step has run its full duration: close it and end the subject. */
        data object Complete : Event
        /** The sequence cannot continue (camera lost too long); the runner is already in [Phase.ABORTED]. */
        data class Abort(val stepNumber: Int, val reason: String) : Event
    }

    var phase = Phase.IDLE; private set
    /** 0-based index of the current (or last) step. */
    private var stepIndex = 0
    private var stepStartedAt = 0L
    private var notLiveSince: Long? = null
    private var armedAt: Long? = null

    val running: Boolean get() = phase == Phase.RUNNING
    val stepNumber: Int get() = stepIndex + 1
    val totalSteps: Int get() = plan.size
    /** Gain of the current step: true = High. */
    val stepHigh: Boolean get() = plan.getOrElse(stepIndex) { true }

    /** Begins the sequence at step 1 (the caller has just put the camera in the plan's first gain). */
    fun start(nowMs: Long) {
        phase = Phase.RUNNING; stepIndex = 0; stepStartedAt = nowMs; notLiveSince = null; armedAt = null
    }

    /** Whole seconds left in the current step (rounded up), 0 when it has elapsed or nothing runs. */
    fun secondsLeft(nowMs: Long): Int {
        if (!running) return 0
        val left = stepMs - (nowMs - stepStartedAt).coerceAtLeast(0)
        return if (left <= 0) 0 else ((left + 999) / 1000).toInt()
    }

    /**
     * Call periodically while running. [cameraLive] is whether frames are currently arriving ([cameraStreaming]); a camera that is briefly not live
     * (a gain command can re-enumerate the device) is tolerated for [notLiveGraceMs], after which the sequence aborts. A step boundary
     * is never crossed while the camera is not live: the next gain command waits for it.
     */
    fun tick(nowMs: Long, cameraLive: Boolean): Event {
        if (!running) return Event.None
        if (cameraLive) notLiveSince = null
        else {
            val since = notLiveSince ?: nowMs.also { notLiveSince = it }
            if (nowMs - since >= notLiveGraceMs) return abort("camera not streaming for ${(nowMs - since) / 1000} s")
        }
        if (nowMs - stepStartedAt < stepMs) return Event.None
        if (stepIndex + 1 >= plan.size) { phase = Phase.COMPLETE; armedAt = null; return Event.Complete }
        if (!cameraLive) return Event.None
        stepIndex++; stepStartedAt = nowMs; armedAt = null
        return Event.Advance(stepNumber, plan[stepIndex])
    }

    /** Stops the sequence early (user abort, capture ended, camera lost). Keeps the step number for the log; the phase only changes while running. */
    fun abort(reason: String): Event.Abort {
        val e = Event.Abort(stepNumber, reason)
        if (running) { phase = Phase.ABORTED; armedAt = null }
        return e
    }

    /**
     * Two-tap abort so a stray tap cannot cut a subject off: the first tap arms it for [abortConfirmWindowMs]; a second tap at least
     * [abortArmDelayMs] later (a double-tap is ignored) confirms. Returns true when the abort is confirmed.
     */
    fun requestAbort(nowMs: Long): Boolean {
        if (!running) return false
        val a = armedAt
        if (a == null || nowMs - a > abortConfirmWindowMs) { armedAt = nowMs; return false }
        return nowMs - a >= abortArmDelayMs
    }
    fun abortArmed(nowMs: Long): Boolean = running && armedAt?.let { nowMs - it <= abortConfirmWindowMs } == true

    /** Back to idle (new capture, or the next subject starts). */
    fun reset() { phase = Phase.IDLE; stepIndex = 0; stepStartedAt = 0L; notLiveSince = null; armedAt = null }

    companion object {
        /**
         * Whether frames are arriving: the newest frame was delivered no more than [FRAME_STALE_MS] before [nowMs]. Frame activity is the single
         * health signal for every source (a real camera or the simulated Demo stream), so no source is mistaken for "not streaming" because of
         * its status label. Pure; [lastFrameAtMs] is null before the first frame.
         */
        fun cameraStreaming(lastFrameAtMs: Long?, nowMs: Long): Boolean = lastFrameAtMs != null && nowMs - lastFrameAtMs <= FRAME_STALE_MS
        /** No frame for this long counts as "not streaming" (a NUC hold or gain-switch freeze is shorter or is covered by [NOT_LIVE_GRACE_MS]). */
        const val FRAME_STALE_MS = 2_000L
        /** A not-streaming camera is tolerated this long (device re-enumeration after a gain command) before the sequence is abandoned. */
        const val NOT_LIVE_GRACE_MS = 15_000L
        const val ABORT_ARM_DELAY_MS = 400L
        const val ABORT_CONFIRM_WINDOW_MS = 3_000L
        /** Start taps are ignored this long after a sequence ended, so a stop request's second tap cannot start the next subject. */
        const val START_LOCKOUT_MS = 1_500L
    }
}
