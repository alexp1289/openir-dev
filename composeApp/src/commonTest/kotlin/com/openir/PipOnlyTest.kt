package com.openir

import com.openir.settings.AppSettings
import com.openir.ui.SettingsAvailability
import com.openir.ui.SettingsCatalog
import com.openir.ui.SettingsSearch
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PipOnlyTest {
    private val retired = listOf("pip.mode", "pip.alpha", "pip.edges", "pip.windowSize", "pip.offsetX", "pip.offsetY", "pip.scale")

    @Test fun retiredOverlayKeysAreForgottenOnStartup() {
        val store = MapSettings()
        retired.forEach { store.putString(it, "OVERLAY") }
        store.putString("pip.enabled", "true") // preferences are stored as strings
        val s = AppSettings(store)
        retired.forEach { assertFalse(store.hasKey(it), "$it should be removed") }
        assertTrue(s.pipEnabled, "the PiP on/off setting is kept")
    }

    @Test fun importingAnOldProfileDropsTheRetiredKeys() {
        val store = MapSettings()
        val s = AppSettings(store)
        val old = """{"format":"openir-settings","version":1,"settings":{"pip.mode":"OVERLAY","pip.alpha":"0.5","pip.scale":"2.0","pip.mirror":"true"}}"""
        s.importJson(old)
        assertTrue(s.pipMirror, "current keys are still imported")
        retired.forEach { assertFalse(store.hasKey(it), "$it should be removed") }
    }

    @Test fun searchFindsThePipEntryByOldAndNewWords() {
        val all = SettingsAvailability(hasVisibleCamera = true)
        for (q in listOf("picture", "pip", "webcam", "overlay", "rear camera")) {
            assertTrue(SettingsSearch.search(q, all).any { it.entry.id == SettingsCatalog.VISIBLE_CAMERA.id }, "'$q' should find the PiP entry")
        }
        assertEquals("Picture-in-Picture camera…", SettingsCatalog.VISIBLE_CAMERA.title)
    }
}
