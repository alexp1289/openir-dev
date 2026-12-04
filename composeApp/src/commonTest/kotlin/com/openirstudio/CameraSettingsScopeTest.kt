package com.openirstudio

import com.openirstudio.settings.AppSettings
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraSettingsScopeTest {
    private val p3 = "thermalmaster-p3"; private val other = "acme-640"

    @Test fun tuningOneCameraNeverChangesAnother() {
        val store = MapSettings(); val s = AppSettings(store)
        s.activateCamera(p3, simulated = false)
        s.flip180 = true; s.emissivity = 0.80; s.gainHigh = false
        s.activateCamera(other, simulated = false)
        // The new camera starts from factory defaults...
        assertFalse(s.flip180); assertEquals(0.95, s.emissivity); assertTrue(s.gainHigh)
        s.flip180 = false; s.emissivity = 0.15; s.reflectedC = 40.0; s.gainHigh = true
        // ...and the P3's saved values are untouched.
        s.activateCamera(p3, simulated = false)
        assertTrue(s.flip180); assertEquals(0.80, s.emissivity); assertEquals(20.0, s.reflectedC); assertFalse(s.gainHigh)
    }

    @Test fun valuesSurviveARestart() {
        val store = MapSettings()
        AppSettings(store).apply { activateCamera(p3, false); flip180 = true; distanceM = 3.0 }
        val again = AppSettings(store).apply { activateCamera(p3, false) }
        assertTrue(again.flip180); assertEquals(3.0, again.distanceM)
        assertFalse(AppSettings(store).apply { activateCamera(other, false) }.flip180)
    }

    @Test fun legacyGlobalValuesMoveToTheFirstRealCameraOnly() {
        val store = MapSettings("flip180" to "true", "env.emissivity" to "0.8", "gainHigh" to "false")
        val s = AppSettings(store)
        s.activateCamera("demo", simulated = true)           // Demo Mode must not swallow the user's saved tuning
        assertFalse(s.flip180)
        s.activateCamera(p3, simulated = false)
        assertTrue(s.flip180); assertEquals(0.8, s.emissivity); assertFalse(s.gainHigh)
        assertEquals(null, store.getStringOrNull("flip180"))  // legacy key consumed
        s.activateCamera(other, simulated = false)
        assertFalse(s.flip180); assertEquals(0.95, s.emissivity)
    }

    @Test fun calibrationStaysKeyedPerCameraAndGain() {
        val s = AppSettings(MapSettings())
        s.setCalibration(p3, com.openirstudio.device.GainMode.HIGH, com.openirstudio.core.Calibration(1.0, 1.5))
        assertTrue(s.calibration(other, com.openirstudio.device.GainMode.HIGH).isDefault)
        assertEquals(1.5, s.calibration(p3, com.openirstudio.device.GainMode.HIGH).offsetC)
    }
}
