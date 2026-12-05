package com.openir

import com.openir.core.Isotherm
import com.openir.core.IsothermMode
import com.openir.core.TempUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class IsothermTest {
    private val raw = intArrayOf(10, 50, 100, 150, 200)

    @Test fun aboveHighlightsAtOrOverCut() {
        val argb = IntArray(5) { 7 }
        assertEquals(3, Isotherm.apply(raw, argb, IsothermMode.ABOVE, 100, 99))
        assertContentEquals(intArrayOf(7, 7, 99, 99, 99), argb)
    }

    @Test fun belowHighlightsUnderCut() {
        val argb = IntArray(5) { 7 }
        assertEquals(2, Isotherm.apply(raw, argb, IsothermMode.BELOW, 100, 99))
        assertContentEquals(intArrayOf(99, 99, 7, 7, 7), argb)
    }

    @Test fun nothingMatchesOutsideRange() {
        assertEquals(0, Isotherm.apply(raw, IntArray(5), IsothermMode.ABOVE, 201, 1))
        assertEquals(0, Isotherm.apply(raw, IntArray(5), IsothermMode.BELOW, 10, 1))
    }

    @Test fun unitConversionToCelsius() {
        assertEquals(100.0, Isotherm.toCelsius(212.0, TempUnit.FAHRENHEIT), 1e-9)
        assertEquals(0.0, Isotherm.toCelsius(273.15, TempUnit.KELVIN), 1e-9)
        assertEquals(37.0, Isotherm.toCelsius(37.0, TempUnit.CELSIUS), 1e-9)
        assertEquals(-40.0, Isotherm.toCelsius(-40.0, TempUnit.FAHRENHEIT), 1e-9)
    }

    @Test fun roundTripAndStepsInDisplayUnit() {
        for (u in TempUnit.entries) assertEquals(42.5, Isotherm.toCelsius(Isotherm.fromCelsius(42.5, u), u), 1e-9)
        assertEquals(51.0, Isotherm.step(50.0, TempUnit.CELSIUS, 1.0), 1e-9)
        assertEquals(50.0 + 5.0 / 9.0, Isotherm.step(50.0, TempUnit.FAHRENHEIT, 1.0), 1e-9)
        assertEquals(1000.0, Isotherm.step(999.5, TempUnit.KELVIN, 5.0), 1e-9)
    }
}
