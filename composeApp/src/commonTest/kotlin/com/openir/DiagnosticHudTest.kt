package com.openir

import com.openir.ui.diagnosticHudActions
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
}
