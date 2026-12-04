package com.openirstudio

import com.openirstudio.settings.AppSettings
import com.openirstudio.settings.HudTimeout
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
