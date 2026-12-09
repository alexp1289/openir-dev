package com.openir

import com.openir.settings.AppSettings
import com.openir.settings.HudTimeout
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import com.openir.ui.HudController
import com.openir.ui.effectiveHudTimeout
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HudTimeoutTest {
    @Test fun optionsAndDefault() {
        assertEquals(listOf("5 s", "10 s", "30 s", "Keep Controls Visible"), HudTimeout.entries.map { it.label })
        assertEquals(HudTimeout.S5, AppSettings(MapSettings()).hudTimeout)
    }

    @Test fun savedFourSecondPreferenceFallsBackToFiveSeconds() {
        val store = MapSettings("hudTimeout" to "S4")
        assertEquals(HudTimeout.S5, AppSettings(store).hudTimeout)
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

    @Test fun hudStaysVisibleDuringCaptureThenHidesNormally() {
        val hud = HudController()
        hud.tick(effectiveHudTimeout(0, true))
        assertTrue(hud.visible, "never hides while capturing")
        hud.tick(effectiveHudTimeout(0, false))
        assertTrue(!hud.visible, "zero-second timeout hides once capture ends")
    }
}
