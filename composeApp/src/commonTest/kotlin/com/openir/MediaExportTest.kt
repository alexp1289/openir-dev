package com.openir

import com.openir.core.MediaExportPlan
import com.openir.settings.AppSettings
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaExportTest {
    @Test fun defaultsToIncludingOverlays() {
        val s = AppSettings(MapSettings())
        assertTrue(s.includeOverlaysInMedia)
        assertEquals(MediaExportPlan(overlays = true, scaleBar = true), s.mediaExportPlan)
    }

    @Test fun settingPersistsAcrossRestart() {
        val store = MapSettings()
        AppSettings(store).includeOverlaysInMedia = false
        assertFalse(AppSettings(store).includeOverlaysInMedia)
        AppSettings(store).includeOverlaysInMedia = true
        assertTrue(AppSettings(store).includeOverlaysInMedia)
    }

    @Test fun microphoneNarrationDefaultsOnAndPersists() {
        val store = MapSettings()
        assertTrue(AppSettings(store).recordAudio)
        AppSettings(store).recordAudio = false
        assertFalse(AppSettings(store).recordAudio)
    }

    @Test fun cleanPipelineHasNeitherOverlaysNorScaleBar() {
        assertEquals(MediaExportPlan(false, false), MediaExportPlan.of(includeOverlays = false, showScaleBar = true))
        val s = AppSettings(MapSettings()).apply { includeOverlaysInMedia = false; showScaleBar = true }
        assertEquals(MediaExportPlan(false, false), s.mediaExportPlan)
    }

    @Test fun overlayPipelineHonoursScaleBarToggle() {
        assertEquals(MediaExportPlan(true, true), MediaExportPlan.of(true, true))
        assertEquals(MediaExportPlan(true, false), MediaExportPlan.of(true, false))
    }
}
