package com.openir

import com.openir.ui.diagnosticHudActions
import com.openir.ui.gainCountdownSeconds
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
