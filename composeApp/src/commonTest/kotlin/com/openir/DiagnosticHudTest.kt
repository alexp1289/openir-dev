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
        assertNull(gainCountdownSeconds(null, 5_000))
        assertEquals(120, gainCountdownSeconds(1_000, 1_000))
        assertEquals(120, gainCountdownSeconds(1_000, 1_500))
        assertEquals(119, gainCountdownSeconds(1_000, 2_100))
        assertEquals(1, gainCountdownSeconds(1_000, 120_500))
        assertEquals(0, gainCountdownSeconds(1_000, 121_000))
        assertEquals(0, gainCountdownSeconds(1_000, 90_000))
        assertEquals(120, gainCountdownSeconds(10_000, 5_000)) // clock skew never exceeds 120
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
        assertEquals("High Gain · 110s", r.text); assertFalse(r.done)
    }
    @Test fun completedStepGetsCheckmark() {
        val l = log(); l.begin(true, 0)
        val r = l.rows(120_000).single()
        assertEquals("High Gain · 0s ✓", r.text); assertTrue(r.done)
    }
    @Test fun stepsStackInOrderHighLowHigh() {
        val l = log(); l.begin(true, 0); l.switchTo(false, 120_000); l.switchTo(true, 240_000)
        val rows = l.rows(300_000)
        assertEquals(listOf("High Gain · 0s ✓", "Low Gain · 0s ✓", "High Gain · 15s"), rows.map { it.text })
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

    @Test fun planIsHighLowHighLowAtOneHundredTwentySeconds() {
        assertEquals(listOf(true, false, true, false), com.openir.diag.GainSequence.PLAN)
        assertEquals(120, com.openir.diag.GainSequence.STEP_SECONDS)
        assertEquals(120_000L, com.openir.diag.GainStepStats.DURATION_MS)
    }
    @Test fun fourStepsStackAndHintsFollowThePlan() {
        val l = log(); l.begin(true, 0)
        assertEquals(null, l.nextHint(10_000)) // still counting down
        assertEquals("Next: Low Gain (step 2 of 4)", l.nextHint(120_000))
        l.switchTo(false, 120_000); l.switchTo(true, 240_000)
        assertEquals("Next: Low Gain (step 4 of 4)", l.nextHint(360_000))
        l.switchTo(false, 360_000)
        val rows = l.rows(480_000)
        assertEquals(listOf("High Gain · 0s ✓", "Low Gain · 0s ✓", "High Gain · 0s ✓", "Low Gain · 0s ✓"), rows.map { it.text })
        assertEquals("All 4 steps done · tap Subject to end", l.nextHint(480_000))
    }
}
