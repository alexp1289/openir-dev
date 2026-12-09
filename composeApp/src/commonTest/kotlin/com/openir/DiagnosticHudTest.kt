package com.openir

import com.openir.diag.GainSequenceRunner.Phase
import com.openir.ui.SequenceHud
import com.openir.ui.diagnosticHudActions
import com.openir.ui.gainCountdownSeconds
import com.openir.ui.sequenceBanner
import com.openir.ui.subjectButtonLabel
import kotlin.test.assertNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticHudTest {
    @Test fun onlyCaptureControlsAreOffered() {
        val a = diagnosticHudActions(false, 0, true, true, true)
        assertEquals(listOf("subject", "nuc", "gain", "stop"), a.map { it.id })
        assertEquals("Start Subject", a[0].label); assertEquals("High Gain", a[2].label)
    }
    @Test fun subjectAndGainLabelsFollowState() {
        val a = diagnosticHudActions(true, 3, false, true, true)
        assertEquals("End Subject #3", a[0].label); assertTrue(a[0].selected); assertEquals("Low Gain", a[2].label)
    }
    @Test fun undeclaredCapabilitiesAreDisabled() {
        val a = diagnosticHudActions(false, 0, true, false, false)
        assertFalse(a[1].enabled); assertFalse(a[2].enabled); assertTrue(a[3].enabled)
    }
    private fun running(step: Int = 2, left: Int = 47, armed: Boolean = false, switching: Boolean = false) =
        SequenceHud(Phase.RUNNING, step, 4, if (step % 2 == 1) "High Gain" else "Low Gain", left, armed, switching)

    @Test fun subjectButtonShowsStepAndCountdownWhileTheSequenceRuns() {
        val a = diagnosticHudActions(true, 1, false, true, true, running())
        assertEquals("Subject #1 · Step 2/4 · 47s", a[0].label); assertTrue(a[0].selected && a[0].enabled)
        assertEquals("Tap again to stop Subject #1", diagnosticHudActions(true, 1, false, true, true, running(armed = true))[0].label)
    }
    @Test fun gainButtonIsLockedWhileTheSequenceOwnsGain() {
        assertFalse(diagnosticHudActions(true, 1, true, true, true, running())[2].enabled)
        assertTrue(diagnosticHudActions(true, 1, true, true, true)[2].enabled, "manual flow keeps its gain toggle")
        assertTrue(diagnosticHudActions(true, 1, true, true, true, running())[1].enabled, "NUC stays available")
        assertEquals(listOf("subject", "nuc", "gain", "stop"), diagnosticHudActions(true, 1, true, true, true, running()).map { it.id })
    }
    @Test fun finishedSubjectNamesTheNextOneOnTheStartButton() {
        val done = SequenceHud(Phase.COMPLETE, 4, 4)
        val a = diagnosticHudActions(false, 1, false, true, true, done)
        assertEquals("Start Subject #2", a[0].label); assertFalse(a[0].selected); assertTrue(a[0].enabled)
        assertEquals("Start Subject", subjectButtonLabel(false, 0, SequenceHud.Idle))
        assertEquals("End Subject #2", subjectButtonLabel(true, 2, SequenceHud.Idle), "no gain switching: manual end as before")
    }
    @Test fun completionBannerIsPersistentAndSaysWhenToStartTheNextSubject() {
        val b = sequenceBanner(1, SequenceHud(Phase.COMPLETE, 4, 4))!!
        assertEquals("Subject #1 COMPLETE ✓", b.title); assertTrue(b.ok)
        assertTrue(b.detail.contains("ready for Subject #2"), b.detail)
        assertNull(sequenceBanner(1, running())); assertNull(sequenceBanner(0, SequenceHud.Idle))
    }
    @Test fun abortedSequenceIsFlaggedAsPartial() {
        val b = sequenceBanner(2, SequenceHud(Phase.ABORTED, 3, 4))!!
        assertEquals("Subject #2 STOPPED at step 3/4", b.title); assertFalse(b.ok)
        assertTrue(b.detail.contains("Partial data logged") && b.detail.contains("Subject #3"), b.detail)
    }
    @Test fun sequenceHudReportsRunningOnlyInThatPhase() {
        assertTrue(running().running)
        assertFalse(SequenceHud(Phase.COMPLETE, 4, 4).running); assertFalse(SequenceHud.Idle.running)
    }

    @Test fun gainCountdownRunsFromTheFullStepToZero() {
        val full = com.openir.diag.GainSequence.STEP_SECONDS // derive from the single definition so a duration change cannot leave stale numbers
        val fullMs = full * 1000L
        assertNull(gainCountdownSeconds(null, 5_000))
        assertEquals(full, gainCountdownSeconds(1_000, 1_000))
        assertEquals(full, gainCountdownSeconds(1_000, 1_500))
        assertEquals(full - 1, gainCountdownSeconds(1_000, 2_100))
        assertEquals(1, gainCountdownSeconds(1_000, 1_000 + fullMs - 500))
        assertEquals(0, gainCountdownSeconds(1_000, 1_000 + fullMs))
        assertEquals(0, gainCountdownSeconds(1_000, 1_000 + fullMs + 60_000))
        assertEquals(full, gainCountdownSeconds(10_000, 5_000)) // clock skew never exceeds the full step
    }
}

class DescribeLogScreenTest {
    @Test fun guidanceCoversSubjectsGainNucAndConditions() {
        val g = com.openir.ui.DescribeLogGuidance.joinToString(" ")
        listOf("Subject #1", "Subject #2", "gain", "NUC", "conditions").forEach { assertTrue(g.contains(it), it) }
    }
    @Test fun describeLogReturnsToLiveAndIsNotUnderSettings() {
        assertEquals(com.openir.ui.Screen.LIVE, com.openir.ui.Screen.DESCRIBE_LOG.parent)
    }
}

class GainStepLogTest {
    private fun log() = com.openir.ui.GainStepLog()
    @Test fun subjectStartShowsHighGainCountdown() {
        val l = log(); l.begin(true, 1_000)
        val r = l.rows(11_000).single()
        assertEquals("High Gain · 80s", r.text); assertFalse(r.done)
    }
    @Test fun completedStepGetsCheckmark() {
        val l = log(); l.begin(true, 0)
        val r = l.rows(90_000).single()
        assertEquals("High Gain · 0s ✓", r.text); assertTrue(r.done)
    }
    @Test fun stepsStackInOrderHighLowHigh() {
        val l = log(); l.begin(true, 0); l.switchTo(false, 90_000); l.switchTo(true, 180_000)
        val rows = l.rows(225_000)
        assertEquals(listOf("High Gain · 0s ✓", "Low Gain · 0s ✓", "High Gain · 45s"), rows.map { it.text })
        assertEquals(listOf(true, true, false), rows.map { it.done })
    }
    @Test fun sameGainDoesNotAddAStepAndClearResets() {
        val l = log(); l.begin(true, 0); l.switchTo(true, 5_000)
        assertEquals(1, l.steps.size)
        l.clear(); assertTrue(l.rows(0).isEmpty())
    }
    @Test fun noUndeclaredLabels() {
        val l = log(); l.begin(false, 0)
        assertTrue(l.rows(0).single().text.startsWith("Low Gain"))
    }

    @Test fun stoppedRunFreezesRowsAndKeepsFinishedCheckmarks() {
        val l = log(); l.begin(true, 0); l.switchTo(false, 90_000)
        l.stop(130_000)
        val rows = l.rows(400_000) // later: nothing keeps counting down
        assertEquals(listOf("High Gain · 0s ✓", "Low Gain · stopped"), rows.map { it.text })
        assertEquals(listOf(true, false), rows.map { it.done })
        l.begin(true, 500_000); assertEquals("High Gain · 80s", l.rows(510_000).single().text, "a new subject clears the stop")
    }
    @Test fun stopAfterTheLastStepFinishedStillShowsAllChecks() {
        val l = log(); l.begin(true, 0); l.stop(90_000)
        assertEquals("High Gain · 0s ✓", l.rows(95_000).single().text)
    }

    @Test fun planIsHighLowHighLowAtNinetySeconds() {
        assertEquals(listOf(true, false, true, false), com.openir.diag.GainSequence.PLAN)
        assertEquals(90, com.openir.diag.GainSequence.STEP_SECONDS)
        assertEquals(90_000L, com.openir.diag.GainStepStats.DURATION_MS)
    }
    @Test fun fourStepsStackAndHintsFollowThePlan() {
        val l = log(); l.begin(true, 0)
        assertEquals(null, l.nextHint(10_000)) // still counting down
        assertEquals("Next: Low Gain (step 2 of 4)", l.nextHint(90_000))
        l.switchTo(false, 90_000); l.switchTo(true, 180_000)
        assertEquals("Next: Low Gain (step 4 of 4)", l.nextHint(270_000))
        l.switchTo(false, 270_000)
        val rows = l.rows(360_000)
        assertEquals(listOf("High Gain · 0s ✓", "Low Gain · 0s ✓", "High Gain · 0s ✓", "Low Gain · 0s ✓"), rows.map { it.text })
        assertEquals("All 4 steps done · tap Subject to end", l.nextHint(360_000))
    }
}
