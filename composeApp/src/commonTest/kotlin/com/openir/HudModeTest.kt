package com.openir

import com.openir.diag.buildSessionHeader
import com.openir.ui.HudMode
import com.openir.ui.hudModeHeaderLines
import com.openir.ui.hudToggles
import com.openir.ui.selectHudMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HudModeTest {
    @Test fun exactlyOneToggleIsOn() {
        HudMode.entries.forEach { m ->
            val t = hudToggles(m, false)
            assertEquals(1, t.count { it.on }); assertTrue(t.single { it.on }.mode == m)
        }
    }
    @Test fun turningOneOnTurnsTheOtherOff() {
        val next = selectHudMode(HudMode.STANDARD, HudMode.DIAGNOSTIC, logActive = false)
        assertEquals(HudMode.DIAGNOSTIC, next)
        assertEquals(listOf(false, true), hudToggles(next, false).map { it.on })
        assertEquals(HudMode.STANDARD, selectHudMode(next, HudMode.STANDARD, false))
    }
    @Test fun tappingTheActiveToggleNeverTurnsBothOff() {
        assertEquals(HudMode.STANDARD, selectHudMode(HudMode.STANDARD, HudMode.STANDARD, false))
    }
    @Test fun bothTogglesAreLockedWhileLogging() {
        assertTrue(hudToggles(HudMode.STANDARD, true).none { it.enabled })
        assertTrue(hudToggles(HudMode.DIAGNOSTIC, false).all { it.enabled })
        assertEquals(HudMode.STANDARD, selectHudMode(HudMode.STANDARD, HudMode.DIAGNOSTIC, logActive = true), "change refused mid-session")
    }
    @Test fun headerCarriesTheMarker() {
        assertEquals(listOf("hud_mode=standard", "HUD mode: Standard HUD"), hudModeHeaderLines(HudMode.STANDARD))
        val h = buildSessionHeader(listOf("env"), "Demo", null, null, emptyList(), emptyList(), emptyList(), hudMode = hudModeHeaderLines(HudMode.DIAGNOSTIC))
        assertTrue("hud_mode=diagnostic" in h); assertFalse("hud_mode=standard" in h)
        assertEquals("env", h.first()); assertEquals("hud_mode=diagnostic", h[1])
    }
    @Test fun unknownIdFallsBackToStandard() {
        assertEquals(HudMode.STANDARD, HudMode.fromId(null)); assertEquals(HudMode.DIAGNOSTIC, HudMode.fromId("diagnostic"))
    }
}
