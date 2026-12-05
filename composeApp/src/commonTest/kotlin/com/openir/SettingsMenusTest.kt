package com.openir

import com.openir.settings.AppSettings
import com.openir.settings.SuperResMode
import com.openir.ui.Screen
import com.openir.ui.captureSummary
import com.openir.ui.displaySummary
import com.openir.ui.hudSummary
import com.openir.ui.settingsSubmenus
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsMenusTest {
    @Test fun threeSubmenusReturnToRootSettingsOnBack() {
        assertEquals(listOf(Screen.SETTINGS_DISPLAY, Screen.SETTINGS_HUD, Screen.SETTINGS_CAPTURE), settingsSubmenus)
        for (m in settingsSubmenus) assertEquals(Screen.SETTINGS, m.parent, "$m")
        assertEquals(Screen.LIVE, Screen.SETTINGS.parent) // second Back leaves Settings
        // Existing sub-pages keep their own parents.
        assertEquals(Screen.SETTINGS, Screen.DIAGNOSTICS.parent)
        assertEquals(Screen.SETTINGS, Screen.SUPPORTED_CAMERAS.parent)
    }

    @Test fun rootSummariesReflectLiveSettings() {
        val s = AppSettings(MapSettings())
        assertTrue(displaySummary(s, SuperResMode.OFF).contains("Super resolution Off"))
        assertTrue(displaySummary(s, SuperResMode.CPU).contains("Super resolution CPU"))
        assertTrue(displaySummary(s, SuperResMode.GPU, 160, 120).contains("GPU · 160×120 → 320×240"))
        s.invertPalette = true
        assertTrue(displaySummary(s, SuperResMode.OFF).contains("inverted"))
        s.showScaleBar = false; s.isothermEnabled = true
        assertTrue(hudSummary(s).contains("Scale bar off") && hudSummary(s).contains("Isotherm on"))
        s.includeOverlaysInMedia = false
        assertTrue(captureSummary(s, "Downloads/OpenIR").let { it.startsWith("Downloads/OpenIR") && it.contains("Overlays in media off") })
    }

    @Test fun gpuStaysGatedWhereverTheSelectorLives() {
        val s = AppSettings(MapSettings())
        assertEquals(SuperResMode.OFF, s.superResMode)
        assertEquals(false, s.setSuperRes(SuperResMode.GPU, supportsGpu = false))
        assertEquals(SuperResMode.OFF, s.superResMode)
    }
}
