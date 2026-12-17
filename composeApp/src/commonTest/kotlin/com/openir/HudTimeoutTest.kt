package com.openir

import com.openir.settings.AppSettings
import com.openir.settings.HudTimeout
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import com.openir.ui.HudController
import com.openir.ui.diagnosticHudShown
import com.openir.ui.effectiveHudTimeout
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HudTimeoutTest {
    @Test fun optionsAndDefault() {
        assertEquals(listOf("5 s", "10 s", "30 s", "Keep Controls Visible"), HudTimeout.entries.map { it.label })
        assertEquals(HudTimeout.S10, AppSettings(MapSettings()).hudTimeout)
    }

    @Test fun savedFourSecondPreferenceFallsBackToTheDefault() {
        val store = MapSettings("hudTimeout" to "S4")
        assertEquals(HudTimeout.S10, AppSettings(store).hudTimeout)
    }

    @Test fun savedChoiceIsKept() {
        assertEquals(HudTimeout.S30, AppSettings(MapSettings("hudTimeout" to "S30")).hudTimeout)
    }

    @Test fun diagnosticCaptureDisablesAutoHide() {
        assertNull(effectiveHudTimeout(5, true))
        assertNull(effectiveHudTimeout(null, true))
    }

    @Test fun normalTimeoutUnchangedWithoutCapture() {
        assertEquals(5, effectiveHudTimeout(5, false))
        assertEquals(30, effectiveHudTimeout(30, false))
        assertNull(effectiveHudTimeout(null, false))
    }

    @Test fun diagnosticHudCannotBeHiddenByIdleOrCleanViewWhileCapturing() {
        assertTrue(diagnosticHudShown(hudVisible = false, cleanView = true, multiWindow = false, diagnosticCaptureActive = true))
        assertTrue(diagnosticHudShown(true, false, false, false))
        assertFalse(diagnosticHudShown(false, false, false, false), "idle-hidden without a capture")
        assertFalse(diagnosticHudShown(true, true, false, false), "clean view without a capture")
        assertFalse(diagnosticHudShown(true, false, true, true), "split-screen shows the image only")
    }

    @Test fun hudStaysVisibleDuringCaptureThenHidesNormally() {
        val hud = HudController()
        hud.tick(effectiveHudTimeout(0, true))
        assertTrue(hud.visible, "never hides while capturing")
        hud.tick(effectiveHudTimeout(0, false))
        assertTrue(!hud.visible, "zero-second timeout hides once capture ends")
    }
}
