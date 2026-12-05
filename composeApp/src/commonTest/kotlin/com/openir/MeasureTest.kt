package com.openir

import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiStats
import com.openir.core.SpotSet
import com.openir.core.TempUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeasureTest {
    @Test fun spotCoordinatesAreClamped() {
        val s = SpotSet().add(NormPoint(-0.5f, 1.7f))
        assertEquals(NormPoint(0f, 1f), s.points[0])
        assertEquals(NormPoint(1f, 0f), s.move(0, NormPoint(9f, -9f)).points[0])
        assertEquals(255 to 191, NormPoint(1f, 1f).pixel(256, 192))
        assertEquals(159 to 0, NormPoint(1f, 0f).pixel(160, 120))
    }

    @Test fun addAndRemoveSpotsRespectsLimit() {
        var s = SpotSet()
        repeat(7) { s = s.add(NormPoint(it / 10f, 0.5f)) }
        assertEquals(SpotSet.MAX, s.size); assertTrue(s.isFull)
        s = s.removeAt(1)
        assertEquals(4, s.size); assertEquals(0.2f, s.points[1].x)
        assertEquals(4, s.removeAt(99).size)
        s = s.add(NormPoint(0.9f, 0.9f)); assertEquals(5, s.size)
        assertEquals(2, s.nearest(NormPoint(0.31f, 0.5f), 0.05f))
        assertEquals(-1, s.nearest(NormPoint(0.5f, 0.0f), 0.05f))
        assertTrue(SpotSet().isEmpty)
    }

    // 4x4 matrix, raw value == celsius * 10; ROI covers the inner 2x2 (raw 55,66 / 95,106 style values below).
    private val raw = IntArray(16) { it * 10 } // 0..150
    private fun c(r: Int) = r / 10.0

    @Test fun roiStatsCelsius() {
        val box = RoiBox(NormPoint(0.75f, 0.75f), NormPoint(0.25f, 0.25f)) // corners given reversed
        val st = RoiStats.measure(raw, 4, 4, box, ::c)
        // covers x 1..3, y 1..3 -> indices 5,6,7,9,10,11,13,14,15
        assertEquals(listOf(1, 1, 3, 3), box.pixelBounds(4, 4).toList())
        assertEquals(9, st.pixels)
        assertEquals(5.0, st.minC, 1e-9); assertEquals(15.0, st.maxC, 1e-9)
        assertEquals(10.0, st.avgC, 1e-9); assertEquals(10.0, st.deltaC, 1e-9)
    }

    @Test fun roiTextAcrossUnits() {
        val st = RoiStats(5.0, 15.0, 10.0, 9)
        assertEquals("5.0°C", st.minText(TempUnit.CELSIUS, 1))
        assertEquals("41.0°F", st.minText(TempUnit.FAHRENHEIT, 1))
        assertEquals("278.15 K", st.minText(TempUnit.KELVIN, 2))
        assertEquals("50.0°F", st.avgText(TempUnit.FAHRENHEIT, 1))
        assertEquals("10.0°C", st.deltaText(TempUnit.CELSIUS, 1))
        assertEquals("18.0°F", st.deltaText(TempUnit.FAHRENHEIT, 1)) // difference: x9/5, no +32
        assertEquals("10.0 K", st.deltaText(TempUnit.KELVIN, 1))      // difference: no +273.15
        assertEquals("288.15 K", st.maxText(TempUnit.KELVIN, 2))
    }

    @Test fun roiClampedAndAtLeastOnePixel() {
        val box = RoiBox(NormPoint(-3f, 0.5f), NormPoint(0.0f, 9f))
        val b = box.pixelBounds(256, 192)
        assertEquals(0, b[0]); assertTrue(b[2] >= b[0]); assertEquals(191, b[3])
        val tiny = RoiBox(NormPoint(0.5f, 0.5f), NormPoint(0.5f, 0.5f))
        assertEquals(1, RoiStats.measure(IntArray(160 * 120), 160, 120, tiny) { 1.0 }.pixels)
    }
}
