package com.openir

import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiStats
import com.openir.core.RoiStatsCache
import com.openir.core.placeSpotLabel
import com.openir.core.SpotLabelPlacer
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

    @Test fun roiStatsCacheReusesResultUntilInputsChange() {
        val cache = RoiStatsCache()
        val box = RoiBox(NormPoint(0.25f, 0.25f), NormPoint(0.75f, 0.75f))
        val a = cache.measure(raw, 4, 4, box, "k", ::c)
        // Sub-pixel drag: same pixel bounds, same frame -> no rescan, same instance.
        val nudged = RoiBox(NormPoint(0.26f, 0.26f), NormPoint(0.76f, 0.76f))
        assertTrue(a === cache.measure(raw, 4, 4, nudged, "k", ::c))
        assertEquals(1, cache.scans)
        // Different pixel bounds, new frame array, or new radiometry key each force a rescan.
        cache.measure(raw, 4, 4, RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f)), "k", ::c); assertEquals(2, cache.scans)
        cache.measure(raw.copyOf(), 4, 4, RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f)), "k", ::c); assertEquals(3, cache.scans)
        val b = cache.measure(raw, 4, 4, RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f)), "other") { it / 5.0 }
        assertEquals(4, cache.scans)
        assertEquals(b.maxC, cache.measure(raw, 4, 4, RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f)), "other") { it / 5.0 }.maxC)
        assertEquals(4, cache.scans)
    }

    @Test fun spotMoveToSamePointReturnsSameSet() {
        val s = SpotSet().add(NormPoint(0.5f, 0.5f))
        assertTrue(s === s.move(0, NormPoint(0.5f, 0.5f)))
        assertTrue(s !== s.move(0, NormPoint(0.6f, 0.5f)))
    }

    private val L = 0f; private val T = 0f; private val R = 400f; private val B = 300f

    @Test fun spotLabelBesideCrosshairInTheMiddle() {
        val p = placeSpotLabel(100f, 150f, 60f, 20f, 16f, L, T, R, B)
        assertEquals(116f, p.x); assertEquals(140f, p.y)
        // Near the right edge it flips to the left side instead.
        assertEquals(350f - 16f - 60f, placeSpotLabel(350f, 150f, 60f, 20f, 16f, L, T, R, B).x)
    }

    @Test fun spotLabelFlipsBelowNearTopEdgeAndStaysInside() {
        val p = placeSpotLabel(200f, 4f, 60f, 20f, 16f, L, T, R, B)
        assertEquals(20f, p.y)               // below the crosshair, not clipped above the viewport
        assertEquals(170f, p.x)              // centred on the crosshair
        val left = placeSpotLabel(5f, 4f, 60f, 20f, 16f, L, T, R, B)
        assertEquals(0f, left.x); assertTrue(left.y >= T)
        val right = placeSpotLabel(398f, 4f, 60f, 20f, 16f, L, T, R, B)
        assertEquals(340f, right.x); assertTrue(right.x + 60f <= R)
    }

    @Test fun spotLabelRespectsReservedRightBound() {
        val p = placeSpotLabel(330f, 150f, 60f, 20f, 16f, L, T, 360f, B) // scale bar occupies x > 360
        assertTrue(p.x + 60f <= 360f)
        val top = placeSpotLabel(350f, 2f, 60f, 20f, 16f, L, T, 360f, B)
        assertTrue(top.x + 60f <= 360f && top.y >= T)
    }

    @Test fun spotIdsAreStableAndReusedLowestFirst() {
        var s = SpotSet()
        repeat(3) { s = s.add(NormPoint(it / 10f, 0.5f)) }
        assertEquals(listOf("P1", "P2", "P3"), (0 until 3).map { s.labelAt(it) })
        s = s.removeAt(1)                                     // P2 goes, P3 keeps its name
        assertEquals(listOf("P1", "P3"), (0 until s.size).map { s.labelAt(it) })
        s = s.add(NormPoint(0.9f, 0.9f))                      // the freed id comes back first
        assertEquals(listOf(1, 3, 2), (0 until s.size).map { s.idAt(it) })
        val moved = s.move(0, NormPoint(0.5f, 0.5f))
        assertEquals(s.idAt(0), moved.idAt(0))
        assertEquals(s.labelAt(2), "P2")
        repeat(5) { s = s.add(NormPoint(0.1f, 0.1f)) }
        assertEquals(setOf(1, 2, 3, 4, 5), (0 until s.size).map { s.idAt(it) }.toSet())
    }

    @Test fun spotPillsDodgeEachOtherAndStayInsideTheViewport() {
        val pl = SpotLabelPlacer()
        // Two crosshairs 10 px apart: default slots collide, the second pill must move clear of the first.
        pl.place(100f, 100f, 60f, 16f, 12f, 0f, 0f, 400f, 300f); val ax = pl.x; val ay = pl.y
        pl.place(110f, 100f, 60f, 16f, 12f, 0f, 0f, 400f, 300f); val bx = pl.x; val by = pl.y
        val overlap = ax < bx + 60f && ax + 60f > bx && ay < by + 16f && ay + 16f > by
        assertTrue(!overlap, "pills overlap: ($ax,$ay) vs ($bx,$by)")
        assertTrue(bx >= 0f && bx + 60f <= 400f && by >= 0f && by + 16f <= 300f)
        // A lone pill keeps the default slot (right of the crosshair, vertically centred).
        pl.reset(); pl.place(100f, 100f, 60f, 16f, 12f, 0f, 0f, 400f, 300f)
        assertEquals(112f, pl.x); assertEquals(92f, pl.y)
        // Many stacked spots never leave the viewport and never throw past the placer's capacity.
        pl.reset()
        repeat(12) { pl.place(399f, 1f, 60f, 16f, 12f, 0f, 0f, 400f, 300f); assertTrue(pl.x >= 0f && pl.x + 60f <= 400f && pl.y >= 0f && pl.y + 16f <= 300f) }
    }
}
