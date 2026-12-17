package com.openir

import com.openir.settings.AppSettings
import com.openir.settings.SuperResMode
import com.openir.ui.Screen
import com.openir.ui.captureSummary
import com.openir.ui.displaySummary
import com.openir.ui.demoSummary
import com.openir.ui.hudSummary
import com.openir.ui.profileSummary
import com.openir.ui.reflectedSummary
import com.openir.ui.SettingsAvailability
import com.openir.ui.SettingsCatalog
import com.openir.ui.SettingsSearch
import com.openir.ui.settingsSubmenus
import com.openir.ui.storageSummary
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
        for (m in listOf(Screen.SETTINGS_DEMO, Screen.SETTINGS_HELP, Screen.SETTINGS_REFLECTED, Screen.SETTINGS_PROFILE, Screen.SETTINGS_USB, Screen.CAMERA_DETAILS)) assertEquals(Screen.SETTINGS, m.parent, "$m")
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

    @Test fun extraSubmenuSummariesReflectLiveSettings() {
        val s = AppSettings(MapSettings())
        assertTrue(demoSummary(true).startsWith("On") && demoSummary(false).startsWith("Off"))
        assertTrue(reflectedSummary(s).contains("22.0"))
        assertTrue(profileSummary(false).startsWith("Factory") && profileSummary(true).startsWith("Custom"))
    }

    @Test fun gpuStaysGatedWhereverTheSelectorLives() {
        val s = AppSettings(MapSettings())
        assertEquals(SuperResMode.OFF, s.superResMode)
        assertEquals(false, s.setSuperRes(SuperResMode.GPU, supportsGpu = false))
        assertEquals(SuperResMode.OFF, s.superResMode)
    }

    @Test fun fileAccessAndStorageIsItsOwnSubmenuUnderSettings() {
        assertEquals(Screen.SETTINGS, Screen.SETTINGS_STORAGE.parent)
        assertEquals(Screen.SETTINGS_STORAGE, SettingsCatalog.STORAGE.screen)
        // Save folder and All Files Access moved out of Capture & Media.
        assertEquals(Screen.SETTINGS_STORAGE, SettingsCatalog.SAVE_FOLDER.screen)
        assertEquals(Screen.SETTINGS_STORAGE, SettingsCatalog.ALL_FILES.screen)
        assertTrue(SettingsCatalog.all.none { it.screen == Screen.SETTINGS_CAPTURE && (it.id == "save_folder" || it.id == "all_files") })
    }

    @Test fun storageSummaryStatesPermissionAndPath() {
        assertEquals("All Files Access: Granted · /OpenIR", storageSummary(true, "/OpenIR"))
        assertEquals("All Files Access: Not granted · Downloads/OpenIR", storageSummary(false, "Downloads/OpenIR"))
        assertEquals("/home/me/OpenIR", storageSummary(null, "/home/me/OpenIR")) // desktop: no permission to report
    }

    @Test fun storageIsFoundBySearchAndAllFilesOnlyWhereItExists() {
        val android = SettingsAvailability(hasAllFilesAccess = true); val desktop = SettingsAvailability()
        fun ids(q: String, a: SettingsAvailability) = SettingsSearch.search(q, a).map { it.entry.id }
        for (q in listOf("file access", "storage", "where are my files")) assertTrue("storage" in ids(q, desktop), q)
        // Device terms land on the specific control (on the same page) and rank it first.
        for (q in listOf("save folder", "sd card", "microsd", "usb drive")) assertEquals("save_folder", ids(q, desktop).first(), q)
        assertTrue("all_files" in ids("all files access", android))
        assertTrue("all_files" !in ids("all files access", desktop))
    }
}
