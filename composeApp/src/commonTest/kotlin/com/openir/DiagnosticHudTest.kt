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
        assertEquals("Start Subject", a[0].label); assertEquals("HIGH", a[2].label)
    }
    @Test fun subjectAndGainLabelsFollowState() {
        val a = diagnosticHudActions(true, 3, false, true, true)
        assertEquals("End Subject #3", a[0].label); assertTrue(a[0].selected); assertEquals("LOW", a[2].label)
    }
    @Test fun undeclaredCapabilitiesAreDisabled() {
        val a = diagnosticHudActions(false, 0, true, false, false)
        assertFalse(a[1].enabled); assertFalse(a[2].enabled); assertTrue(a[3].enabled)
    }
    @Test fun gainCountdownRunsThirtyToZero() {
        assertNull(gainCountdownSeconds(null, 5_000))
        assertEquals(30, gainCountdownSeconds(1_000, 1_000))
        assertEquals(30, gainCountdownSeconds(1_000, 1_500))
        assertEquals(29, gainCountdownSeconds(1_000, 2_100))
        assertEquals(1, gainCountdownSeconds(1_000, 30_500))
        assertEquals(0, gainCountdownSeconds(1_000, 31_000))
        assertEquals(0, gainCountdownSeconds(1_000, 90_000))
        assertEquals(30, gainCountdownSeconds(10_000, 5_000)) // clock skew never exceeds 30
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
