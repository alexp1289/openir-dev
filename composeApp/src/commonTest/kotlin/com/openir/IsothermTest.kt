package com.openir

import com.openir.core.Isotherm
import com.openir.core.IsothermColor
import com.openir.core.IsothermMode
import com.openir.core.TempUnit
import com.openir.settings.AppSettings
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IsothermTest {
    // raw / 10 = Celsius, so raw 600 is exactly 60.0 °C.
    private fun c(raw: Int) = raw / 10.0
    private val raw = intArrayOf(100, 590, 600, 610, 900)

    private fun mask(mode: IsothermMode, thresholdC: Double): List<Boolean> {
        val argb = IntArray(raw.size)
        Isotherm.apply(raw, argb, mode, Isotherm.cutRaw(mode, thresholdC, ::c), 1)
        return argb.map { it == 1 }
    }

    @Test fun aboveIsInclusiveOfTheThreshold() =
        assertEquals(listOf(false, false, true, true, true), mask(IsothermMode.ABOVE, 60.0))

    @Test fun belowIsInclusiveOfTheThreshold() =
        assertEquals(listOf(true, true, true, false, false), mask(IsothermMode.BELOW, 60.0))

    @Test fun thresholdBetweenSamples() {
        assertEquals(listOf(false, false, false, true, true), mask(IsothermMode.ABOVE, 60.5))
        assertEquals(listOf(true, true, true, false, false), mask(IsothermMode.BELOW, 60.5))
    }

    @Test fun applyCountsAndLeavesOtherPixels() {
        val argb = IntArray(5) { 7 }
        assertEquals(3, Isotherm.apply(raw, argb, IsothermMode.ABOVE, Isotherm.cutRaw(IsothermMode.ABOVE, 60.0, ::c), 99))
        assertContentEquals(intArrayOf(7, 7, 99, 99, 99), argb)
    }

    @Test fun frameTriggerDetection() {
        val above = Isotherm.cutRaw(IsothermMode.ABOVE, 60.0, ::c)
        assertTrue(Isotherm.triggered(raw, IsothermMode.ABOVE, above))
        assertFalse(Isotherm.triggered(raw, IsothermMode.ABOVE, Isotherm.cutRaw(IsothermMode.ABOVE, 95.0, ::c)))
        assertTrue(Isotherm.triggered(raw, IsothermMode.BELOW, Isotherm.cutRaw(IsothermMode.BELOW, 10.0, ::c)))
        assertFalse(Isotherm.triggered(raw, IsothermMode.BELOW, Isotherm.cutRaw(IsothermMode.BELOW, 9.0, ::c)))
    }

    @Test fun unitConversionToCelsius() {
        assertEquals(100.0, Isotherm.toCelsius(212.0, TempUnit.FAHRENHEIT), 1e-9)
        assertEquals(0.0, Isotherm.toCelsius(273.15, TempUnit.KELVIN), 1e-9)
        assertEquals(60.0, Isotherm.toCelsius(60.0, TempUnit.CELSIUS), 1e-9)
        for (u in TempUnit.entries) assertEquals(42.5, Isotherm.toCelsius(Isotherm.fromCelsius(42.5, u), u), 1e-9)
    }

    @Test fun steppersMoveInTheDisplayUnit() {
        assertEquals(61.0, Isotherm.step(60.0, TempUnit.CELSIUS, 1.0), 1e-9)
        assertEquals(55.0, Isotherm.step(60.0, TempUnit.CELSIUS, -5.0), 1e-9)
        assertEquals(60.0 + 5.0 / 9.0, Isotherm.step(60.0, TempUnit.FAHRENHEIT, 1.0), 1e-9)
        assertEquals(60.0 + 25.0 / 9.0, Isotherm.step(60.0, TempUnit.FAHRENHEIT, 5.0), 1e-9)
        assertEquals(65.0, Isotherm.step(60.0, TempUnit.KELVIN, 5.0), 1e-9)
        assertEquals(1000.0, Isotherm.step(999.5, TempUnit.KELVIN, 5.0), 1e-9)
    }

    @Test fun pillText() {
        assertEquals("ALARM > 60.0°C", Isotherm.pillText(IsothermMode.ABOVE, 60.0, TempUnit.CELSIUS))
        assertEquals("ALARM < 41.0°F", Isotherm.pillText(IsothermMode.BELOW, 5.0, TempUnit.FAHRENHEIT))
        assertEquals("ALARM > 333.15 K", Isotherm.pillText(IsothermMode.ABOVE, 60.0, TempUnit.KELVIN, 2))
    }

    @Test fun colorsAreTheSpecifiedHex() {
        assertEquals(0xFF00FF66.toInt(), IsothermColor.NEON_GREEN.argb)
        assertEquals(0xFF00E5FF.toInt(), IsothermColor.CYAN.argb)
        assertEquals(0xFFFF00AA.toInt(), IsothermColor.MAGENTA.argb)
    }

    @Test fun settingsDefaultsAndPersistence() {
        val store = MapSettings()
        val s = AppSettings(store)
        assertFalse(s.isothermEnabled); assertEquals(IsothermMode.ABOVE, s.isothermMode)
        assertEquals(60.0, s.isothermThresholdC); assertEquals(IsothermColor.NEON_GREEN, s.isothermColor)
        s.isothermEnabled = true; s.isothermMode = IsothermMode.BELOW; s.isothermThresholdC = 5.5; s.isothermColor = IsothermColor.MAGENTA
        val again = AppSettings(store)
        assertTrue(again.isothermEnabled); assertEquals(IsothermMode.BELOW, again.isothermMode)
        assertEquals(5.5, again.isothermThresholdC); assertEquals(IsothermColor.MAGENTA, again.isothermColor)
    }
}
