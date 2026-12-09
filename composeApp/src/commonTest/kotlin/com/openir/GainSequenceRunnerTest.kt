package com.openir

import com.openir.diag.GainSequence
import com.openir.diag.GainSequenceRunner
import com.openir.diag.GainSequenceRunner.Event
import com.openir.diag.GainSequenceRunner.Phase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GainSequenceRunnerTest {
    private val stepMs = GainSequence.STEP_SECONDS * 1000L
    private fun started(at: Long = 0) = GainSequenceRunner().also { it.start(at) }

    @Test fun idleRunnerDoesNothing() {
        val r = GainSequenceRunner()
        assertEquals(Phase.IDLE, r.phase); assertFalse(r.running)
        assertEquals(Event.None, r.tick(10 * stepMs, true))
        assertEquals(0, r.secondsLeft(0)); assertFalse(r.requestAbort(0))
    }

    @Test fun walksHighLowHighLowThenCompletes() {
        val r = started()
        assertEquals(1, r.stepNumber); assertEquals(4, r.totalSteps); assertTrue(r.stepHigh)
        assertEquals(Event.None, r.tick(stepMs - 1, true))
        assertEquals(Event.Advance(2, false), r.tick(stepMs, true))
        assertEquals(Event.None, r.tick(2 * stepMs - 1, true))
        assertEquals(Event.Advance(3, true), r.tick(2 * stepMs, true))
        assertEquals(Event.Advance(4, false), r.tick(3 * stepMs, true))
        assertEquals(Event.None, r.tick(4 * stepMs - 1, true)); assertTrue(r.running)
        assertEquals(Event.Complete, r.tick(4 * stepMs, true))
        assertEquals(Phase.COMPLETE, r.phase); assertFalse(r.running)
        assertEquals(Event.None, r.tick(10 * stepMs, true), "nothing after completion")
    }

    @Test fun planAndStepLengthComeFromTheSingleDefinition() {
        val r = started()
        assertEquals(GainSequence.PLAN.size, r.totalSteps)
        assertEquals(GainSequence.STEP_SECONDS, r.secondsLeft(0))
        assertEquals(1, r.secondsLeft(stepMs - 500))
        assertEquals(0, r.secondsLeft(stepMs))
    }

    @Test fun nextStepIsTimedFromWhenItsCommandWasSent() {
        val r = started()
        r.tick(stepMs + 250, true) // a late tick: step 2 starts now, not at the nominal boundary
        assertEquals(GainSequence.STEP_SECONDS, r.secondsLeft(stepMs + 250))
        assertEquals(Event.None, r.tick(2 * stepMs + 249, true))
        assertEquals(Event.Advance(3, true), r.tick(2 * stepMs + 250, true))
    }

    @Test fun boundaryWaitsForALiveCameraAndThenSwitches() {
        val r = started()
        assertEquals(Event.None, r.tick(stepMs, false), "no gain command while the camera is away")
        assertEquals(1, r.stepNumber)
        assertEquals(Event.Advance(2, false), r.tick(stepMs + 5_000, true))
    }

    @Test fun finalStepCompletesEvenIfCameraIsMomentarilyAway() {
        val r = started()
        r.tick(stepMs, true); r.tick(2 * stepMs, true); r.tick(3 * stepMs, true)
        assertEquals(Event.None, r.tick(4 * stepMs - 1_000, false))
        assertEquals(Event.Complete, r.tick(4 * stepMs, false), "completing needs no camera command")
    }

    @Test fun briefCameraLossIsToleratedButALongOneAborts() {
        val r = started()
        assertEquals(Event.None, r.tick(1_000, false))
        assertEquals(Event.None, r.tick(1_000 + GainSequenceRunner.NOT_LIVE_GRACE_MS - 1, false))
        assertEquals(Event.None, r.tick(1_000 + GainSequenceRunner.NOT_LIVE_GRACE_MS - 1, true), "live again resets the grace")
        assertEquals(Event.None, r.tick(30_000, false))
        val e = r.tick(30_000 + GainSequenceRunner.NOT_LIVE_GRACE_MS, false)
        assertTrue(e is Event.Abort && e.stepNumber == 1 && e.reason.startsWith("camera not streaming"), e.toString())
        assertEquals(Phase.ABORTED, r.phase); assertEquals(Event.None, r.tick(31_000 + stepMs, true))
    }

    @Test fun abortKeepsTheStepNumberAndOnlyActsWhileRunning() {
        val r = started(); r.tick(stepMs, true); r.tick(2 * stepMs, true)
        val e = r.abort("stopped by user")
        assertEquals(Event.Abort(3, "stopped by user"), e); assertEquals(Phase.ABORTED, r.phase); assertEquals(3, r.stepNumber)
        r.abort("again"); assertEquals(Phase.ABORTED, r.phase)
        val idle = GainSequenceRunner(); idle.abort("x"); assertEquals(Phase.IDLE, idle.phase, "nothing to abort")
    }

    @Test fun stopNeedsTwoSeparateTaps() {
        val r = started()
        assertFalse(r.requestAbort(1_000)); assertTrue(r.abortArmed(1_000))
        assertFalse(r.requestAbort(1_000 + GainSequenceRunner.ABORT_ARM_DELAY_MS - 1), "a double tap does not confirm")
        assertTrue(r.requestAbort(1_000 + GainSequenceRunner.ABORT_ARM_DELAY_MS))
    }

    @Test fun staleArmingExpiresAndRearms() {
        val r = started()
        assertFalse(r.requestAbort(1_000))
        val late = 1_000 + GainSequenceRunner.ABORT_CONFIRM_WINDOW_MS + 1
        assertFalse(r.abortArmed(late))
        assertFalse(r.requestAbort(late), "too late: this tap arms again instead of stopping")
        assertTrue(r.abortArmed(late))
    }

    @Test fun advancingDisarmsAndResetReturnsToIdle() {
        val r = started()
        r.requestAbort(stepMs - 100); r.tick(stepMs, true)
        assertFalse(r.abortArmed(stepMs), "a step boundary clears a pending stop request")
        r.reset(); assertEquals(Phase.IDLE, r.phase)
        r.start(5 * stepMs); assertEquals(1, r.stepNumber); assertTrue(r.running)
    }

    // ---- streaming health: Demo (simulated) frames must count exactly like a real camera's (regression: Demo aborted at 15 s) ----

    /** Plays a run the way App.kt does: a tick every 100 ms, a simulated frame every 40 ms (25 Hz) while [framesAt] says frames flow. */
    private fun play(runner: GainSequenceRunner, untilMs: Long, framesAt: (Long) -> Boolean): List<Pair<Long, Event>> {
        val events = mutableListOf<Pair<Long, Event>>()
        var lastFrame: Long? = null
        var t = 0L
        while (t <= untilMs) {
            if (t % 40 == 0L && framesAt(t)) lastFrame = t
            if (t % 100 == 0L) runner.tick(t, GainSequenceRunner.cameraStreaming(lastFrame, t)).let { if (it != Event.None) events += t to it }
            t += 20
        }
        return events
    }

    @Test fun cameraStreamingFollowsFrameActivityOnly() {
        assertFalse(GainSequenceRunner.cameraStreaming(null, 5_000), "no frame yet")
        assertTrue(GainSequenceRunner.cameraStreaming(1_000, 1_000))
        assertTrue(GainSequenceRunner.cameraStreaming(1_000, 1_000 + GainSequenceRunner.FRAME_STALE_MS))
        assertFalse(GainSequenceRunner.cameraStreaming(1_000, 1_001 + GainSequenceRunner.FRAME_STALE_MS))
    }

    @Test fun demoStreamRunsAllFourStepsWithoutTheNonStreamingAbort() {
        val r = started()
        val events = play(r, 4 * stepMs + 500) { true } // simulated frames never stop, as in Demo Mode
        assertEquals(listOf(Event.Advance(2, false), Event.Advance(3, true), Event.Advance(4, false), Event.Complete), events.map { it.second })
        assertTrue(events.none { it.second is Event.Abort }, "an active simulated stream is never reported as not streaming")
        assertEquals(Phase.COMPLETE, r.phase)
        assertEquals(listOf(stepMs, 2 * stepMs, 3 * stepMs, 4 * stepMs), events.map { it.first }, "exact 90 s steps")
    }

    @Test fun demoStreamSurvivesPastTheOldFifteenSecondAbort() {
        val r = started()
        val events = play(r, GainSequenceRunner.NOT_LIVE_GRACE_MS * 3) { true }
        assertTrue(events.isEmpty() && r.running, "still on step 1 at 45 s")
    }

    @Test fun brieflyPausedFramesDoNotAbort() { // NUC hold / gain-switch freeze: frames pause for a few seconds, then resume
        val r = started()
        val events = play(r, 4 * stepMs + 500) { t -> t < 50_000 || t >= 58_000 }
        assertTrue(events.none { it.second is Event.Abort }); assertEquals(Phase.COMPLETE, r.phase)
    }

    @Test fun aStreamThatReallyStopsStillAbortsAsAPartialSubject() {
        val r = started()
        val events = play(r, 120_000) { t -> t < 30_000 } // frames end at 30 s
        val abort = events.single().second as Event.Abort
        assertEquals(1, abort.stepNumber); assertTrue(abort.reason.startsWith("camera not streaming"))
        val at = events.single().first
        assertTrue(at >= 30_000 + GainSequenceRunner.FRAME_STALE_MS + GainSequenceRunner.NOT_LIVE_GRACE_MS - 200 &&
            at <= 30_000 + GainSequenceRunner.FRAME_STALE_MS + GainSequenceRunner.NOT_LIVE_GRACE_MS + 400, "aborted at $at ms")
        assertEquals(Phase.ABORTED, r.phase)
    }

    @Test fun streamThatResumesAfterAGapKeepsTheRunGoing() {
        val r = started()
        val events = play(r, 4 * stepMs + 500) { t -> t < 20_000 || t >= 31_000 } // 11 s gap: under 2 s stale + 15 s grace
        assertTrue(events.none { it.second is Event.Abort }); assertEquals(Phase.COMPLETE, r.phase)
    }

    @Test fun customPlanIsHonoured() {
        val r = GainSequenceRunner(plan = listOf(true, false), stepMs = 1_000).also { it.start(0) }
        assertEquals(Event.Advance(2, false), r.tick(1_000, true))
        assertEquals(Event.Complete, r.tick(2_000, true))
    }
}
