package com.openir

import com.openir.core.SpanBounds
import com.openir.core.TempUnit
import com.openir.core.spanEndpointCue
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpanBoundsTest {
    private fun near(a: Double, b: Double) = assertTrue(abs(a - b) < 1e-9, "$a != $b")

    @Test fun celsiusPassesThrough() {
        val b = assertNotNull(SpanBounds.fromUnit(TempUnit.CELSIUS, 20.0, 80.0))
        near(b.minC, 20.0); near(b.maxC, 80.0)
    }

    @Test fun fahrenheitConvertsToCelsius() {
        val b = assertNotNull(SpanBounds.fromUnit(TempUnit.FAHRENHEIT, 68.0, 212.0))
        near(b.minC, 20.0); near(b.maxC, 100.0)
    }

    @Test fun kelvinConvertsToCelsius() {
        val b = assertNotNull(SpanBounds.fromUnit(TempUnit.KELVIN, 293.15, 373.15))
        near(b.minC, 20.0); near(b.maxC, 100.0)
    }

    @Test fun storedBoundsFormatBackInActiveUnit() {
        val b = SpanBounds(20.0, 100.0)
        assertEquals("68.0", b.minText(TempUnit.FAHRENHEIT)); assertEquals("212.0", b.maxText(TempUnit.FAHRENHEIT))
        assertEquals("293.2", b.minText(TempUnit.KELVIN)); assertEquals("20.0", b.minText(TempUnit.CELSIUS))
    }

    @Test fun requiresMinBelowMax() {
        assertNull(SpanBounds.fromUnit(TempUnit.CELSIUS, 50.0, 40.0))
        assertNull(SpanBounds.fromUnit(TempUnit.CELSIUS, 50.0, 50.0))
    }

    @Test fun enforcesMinimumSpread() {
        assertNull(SpanBounds.fromUnit(TempUnit.CELSIUS, 20.0, 20.4))
        assertNotNull(SpanBounds.fromUnit(TempUnit.CELSIUS, 20.0, 20.5))
        assertNull(SpanBounds.fromUnit(TempUnit.FAHRENHEIT, 70.0, 70.9))
        assertNotNull(SpanBounds.fromUnit(TempUnit.FAHRENHEIT, 70.0, 71.0))
        assertNull(SpanBounds.fromUnit(TempUnit.KELVIN, 300.0, 300.4))
    }

    @Test fun parsesTextAndRejectsGarbage() {
        assertNotNull(SpanBounds.parse(TempUnit.CELSIUS, " 10,5 ", "30"))
        assertNull(SpanBounds.parse(TempUnit.CELSIUS, "", "30"))
        assertNull(SpanBounds.parse(TempUnit.CELSIUS, "abc", "30"))
        assertNull(SpanBounds.parse(TempUnit.CELSIUS, "NaN", "30"))
    }

    @Test fun manualSpanPersistsAndAutoRangeClearsIt() {
        val store = com.russhwolf.settings.MapSettings()
        val s = com.openir.settings.AppSettings(store)
        assertTrue(!s.spanManual && !s.spanLocked)
        val b = assertNotNull(SpanBounds.fromUnit(TempUnit.FAHRENHEIT, 68.0, 212.0))
        s.spanMinC = b.minC; s.spanMaxC = b.maxC; s.spanManual = true; s.spanLocked = true
        val reloaded = com.openir.settings.AppSettings(store)
        assertTrue(reloaded.spanManual); near(reloaded.spanMinC, 20.0); near(reloaded.spanMaxC, 100.0)
        // Auto Range / second tap on Lock Span: both flags drop, bounds stay stored for the dialog.
        reloaded.spanManual = false; reloaded.spanLocked = false
        assertTrue(!com.openir.settings.AppSettings(store).spanManual)
    }

    @Test fun draggingMaxMovesOnlyMax() {
        val b = SpanBounds(20.0, 80.0).dragged(true, 5.0)
        near(b.minC, 20.0); near(b.maxC, 85.0)
        val d = SpanBounds(20.0, 80.0).dragged(true, -5.0)
        near(d.maxC, 75.0)
    }

    @Test fun draggingMinMovesOnlyMin() {
        val b = SpanBounds(20.0, 80.0).dragged(false, -10.0)
        near(b.minC, 10.0); near(b.maxC, 80.0)
    }

    @Test fun draggedEndpointStopsAtMinimumSpread() {
        val max = SpanBounds(20.0, 80.0).dragged(true, -500.0)
        near(max.minC, 20.0); near(max.maxC, 20.0 + SpanBounds.MIN_SPREAD_C)
        val min = SpanBounds(20.0, 80.0).dragged(false, 500.0)
        near(min.maxC, 80.0); near(min.minC, 80.0 - SpanBounds.MIN_SPREAD_C)
        near(SpanBounds(20.0, 80.0).dragged(false, 500.0, SpanBounds.minSpreadC(TempUnit.FAHRENHEIT)).minC, 80.0 - 5.0 / 9.0)
    }

    @Test fun nonFiniteDragIsIgnored() {
        val b = SpanBounds(20.0, 80.0)
        assertEquals(b, b.dragged(true, Double.NaN))
    }

    @Test fun draggedBoundsAreAcceptedAsManualSpan() {
        // A drag result must always satisfy the same validation the dialog uses.
        val b = SpanBounds(20.0, 80.0).dragged(true, -1000.0)
        assertNotNull(SpanBounds.fromUnit(TempUnit.CELSIUS, b.minC, b.maxC))
    }

    @Test fun endpointCueFollowsLockState() {
        assertEquals("\u21C5", spanEndpointCue(false, true)); assertEquals("\u21C5", spanEndpointCue(false, false))
        assertEquals("\u25B2", spanEndpointCue(true, true)); assertEquals("\u25BC", spanEndpointCue(true, false))
    }

    @Test fun negativeAndThreeDigitEndpointLabels() {
        assertEquals("-20.0°C", TempUnit.CELSIUS.format(-20.0, 1))
        assertEquals("212.0°F", TempUnit.FAHRENHEIT.format(100.0, 1))
        assertEquals("-4.0°F", TempUnit.FAHRENHEIT.format(-20.0, 1))
        assertTrue(TempUnit.FAHRENHEIT.format(-40.0, 1).length <= 8 && TempUnit.CELSIUS.format(550.0, 1).length <= 8) // fits the pill's min width
    }

    @Test fun dragFromAutoSpanKeepsOtherEndAndCrossesZero() {
        val b = SpanBounds(5.0, 40.0).dragged(false, -25.0)
        near(b.minC, -20.0); near(b.maxC, 40.0)
    }
}
