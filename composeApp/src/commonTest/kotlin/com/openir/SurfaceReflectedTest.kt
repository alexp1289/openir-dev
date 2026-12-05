package com.openir

import com.openir.core.Environment
import com.openir.core.SurfaceFinish
import com.openir.core.TempUnit
import com.openir.settings.AppSettings
import com.russhwolf.settings.MapSettings
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SurfaceReflectedTest {
    @Test fun presetsMatchTheSpec() {
        assertEquals(
            listOf("Matte / Skin" to 0.95, "PCB / Solder Mask" to 0.90, "Oxidized Metal" to 0.60, "Shiny Metal" to 0.15),
            SurfaceFinish.entries.map { it.label to it.emissivity },
        )
        assertEquals(0.95, Environment.FACTORY_EMISSIVITY)
    }

    @Test fun selectionAndCustomDetection() {
        assertEquals(SurfaceFinish.PCB, SurfaceFinish.match(0.90))
        assertEquals(SurfaceFinish.SHINY_METAL, SurfaceFinish.match(0.151))
        assertNull(SurfaceFinish.match(0.75)) // custom
        assertEquals("ε0.75", SurfaceFinish.shortLabel(0.75))
        assertEquals("Oxidized", SurfaceFinish.shortLabel(0.60))
        // Tapping "Custom" while a preset is active must yield a value that is no longer a preset.
        for (f in SurfaceFinish.entries) assertNull(SurfaceFinish.match(SurfaceFinish.customSeed(f.emissivity)))
    }

    @Test fun reflectedDefaultIs22AndPersistsPerCamera() {
        val store = MapSettings()
        val s = AppSettings(store).apply { activateCamera("cam-a", false) }
        assertEquals(22.0, s.reflectedC); assertEquals(22.0, Environment().reflectedC)
        s.reflectedC = 30.0
        assertEquals(30.0, AppSettings(store).apply { activateCamera("cam-a", false) }.reflectedC)
        assertEquals(22.0, AppSettings(store).apply { activateCamera("cam-b", false) }.reflectedC)
    }

    @Test fun reflectedUnitConversion() {
        assertEquals(22.0, TempUnit.CELSIUS.toCelsius(22.0), 1e-9)
        assertEquals(22.0, TempUnit.FAHRENHEIT.toCelsius(71.6), 1e-9)
        assertEquals(22.0, TempUnit.KELVIN.toCelsius(295.15), 1e-9)
        for (u in TempUnit.entries) assertEquals(22.0, u.toCelsius(u.fromCelsius(22.0)), 1e-9)
    }

    @Test fun compensationMatchesGreyBodyEquation() {
        val tf = 40.0 + 273.15
        fun expected(e: Double, trC: Double) = ((0.95 * tf.pow(4) + (e - 0.95) * (trC + 273.15).pow(4)) / e).pow(0.25) - 273.15
        for ((e, tr) in listOf(0.60 to 22.0, 0.15 to 22.0, 0.60 to 40.0, 0.90 to 0.0)) {
            val got = Environment(emissivity = e, reflectedC = tr).compensate(40.0)
            assertTrue(abs(got - expected(e, tr)) < 1e-6, "e=$e tr=$tr got=$got")
        }
    }

    @Test fun reflectedTemperatureOnlyMattersOffFactoryEmissivity() {
        assertEquals(40.0, Environment(reflectedC = 60.0).compensate(40.0), 1e-9)                 // e = 0.95: no effect
        val cool = Environment(emissivity = 0.6, reflectedC = 10.0).compensate(40.0)
        val warm = Environment(emissivity = 0.6, reflectedC = 35.0).compensate(40.0)
        assertTrue(cool > warm && cool > 40.0, "hotter surroundings reflect more, so the object is cooler than the low-e estimate: $cool vs $warm")
        assertEquals(40.0, Environment().compensate(40.0), 1e-9)
    }

    @Test fun calibrationPresetsAreTheSurfacePresets() {
        // The Calibration screen renders SurfaceFinish.presets; the Surface picker renders SurfaceFinish.entries.
        assertEquals(SurfaceFinish.entries.map { it.label to it.emissivity }, SurfaceFinish.presets)
        assertEquals(
            listOf("Matte / Skin" to 0.95, "PCB / Solder Mask" to 0.90, "Oxidized Metal" to 0.60, "Shiny Metal" to 0.15),
            SurfaceFinish.presets,
        )
    }

    @Test fun eitherControlWritesTheSameEmissivityAndRoundTrips() {
        val store = MapSettings()
        val s = AppSettings(store).apply { activateCamera("cam-a", false) }
        for ((label, e) in SurfaceFinish.presets) {            // what a Calibration-screen button does: s.emissivity = e
            s.emissivity = e
            assertEquals(e, s.environment.emissivity, label)
            assertEquals(label, SurfaceFinish.match(s.environment.emissivity)?.label)   // the Surface chip / picker reads the same value
            assertEquals(e, AppSettings(store).apply { activateCamera("cam-a", false) }.emissivity, label) // persisted
        }
        s.emissivity = 0.75                                    // old Semi-Gloss value is now custom in both controls
        assertNull(SurfaceFinish.match(s.environment.emissivity))
        assertEquals("ε0.75", SurfaceFinish.shortLabel(s.environment.emissivity))
        s.emissivity = SurfaceFinish.customSeed(0.95)          // "Custom" tapped from a preset
        assertNull(SurfaceFinish.match(s.emissivity))
    }
}
