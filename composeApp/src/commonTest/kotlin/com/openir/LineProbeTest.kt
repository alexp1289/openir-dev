package com.openir

import com.openir.core.LineGeometry
import com.openir.core.LinePlotDock
import com.openir.core.LineProbe
import com.openir.core.LineProfile
import com.openir.core.LineProfileCache
import com.openir.core.MediaExportPlan
import com.openir.core.NormPoint
import com.openir.core.Orientation
import com.openir.core.Rotation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LineProbeTest {
    private val w = 10; private val h = 8
    /** raw = column + 100 * row; "Celsius" = raw / 2, so every sampled pixel is identifiable from its value. */
    private fun matrix() = IntArray(w * h) { (it % w) + 100 * (it / w) }
    private val c: (Int) -> Double = { it / 2.0 }
    /** Normalised centre of native pixel (x, y). */
    private fun at(x: Int, y: Int, ww: Int = w, hh: Int = h) = NormPoint((x + 0.5f) / ww, (y + 0.5f) / hh)
    private fun sample(raw: IntArray, p: LineProbe, ww: Int = w, hh: Int = h) = LineProfile().also { it.fill(raw, ww, hh, p, c) }

    @Test fun horizontalLineTakesOneSamplePerNativePixel() {
        val p = sample(matrix(), LineProbe(at(0, 3), at(9, 3)))
        assertEquals(10, p.count)
        for (i in 0 until 10) { assertEquals(i, p.xs[i]); assertEquals(3, p.ys[i]); assertEquals((i + 300) / 2.0, p.celsius[i]) }
        assertEquals(9f, p.lengthPx)
    }

    @Test fun diagonalAndSteepLinesStepAlongTheMajorAxis() {
        assertEquals(8, sample(matrix(), LineProbe(at(0, 0), at(7, 7))).count)
        val steep = sample(matrix(), LineProbe(at(2, 7), at(4, 0)))
        assertEquals(8, steep.count) // |dy| = 7 dominates |dx| = 2
        assertEquals(2 to 7, steep.xs[0] to steep.ys[0]); assertEquals(4 to 0, steep.xs[7] to steep.ys[7])
    }

    @Test fun degenerateLineIsOneSampleAndSamplesNeverLeaveTheMatrix() {
        assertEquals(1, sample(matrix(), LineProbe(at(4, 4), at(4, 4))).count)
        val p = sample(matrix(), LineProbe(NormPoint(-1f, -1f), NormPoint(2f, 2f))) // clamped into the frame
        assertEquals(10, p.count)
        for (i in 0 until p.count) { assertTrue(p.xs[i] in 0 until w); assertTrue(p.ys[i] in 0 until h) }
    }

    @Test fun avgIsTheMeanOfEverySampleAndFormatsInTheActiveUnit() {
        val p = sample(matrix(), LineProbe(at(0, 3), at(9, 3))) // raw 300..309 -> 150.0..154.5 C
        assertEquals(152.25, p.avgC, 1e-9)
        assertEquals("152.25°C", p.avgText(com.openir.core.TempUnit.CELSIUS, 2))
        val one = sample(matrix(), LineProbe(at(4, 4), at(4, 4))) // single pixel: avg == min == max
        assertEquals(one.minC, one.avgC); assertEquals(one.maxC, one.avgC)
        val refill = p.also { it.fill(matrix(), w, h, LineProbe(at(0, 0), at(9, 0)), c) } // reused buffers must not carry the old sum
        assertEquals(2.25, refill.avgC, 1e-9)
    }

    @Test fun minMaxDeltaAndPositions() {
        val raw = matrix().also { it[3 * w + 2] = 900; it[3 * w + 6] = -40 } // hot at x=2, cold at x=6, on row 3
        val p = sample(raw, LineProbe(at(0, 3), at(9, 3)))
        assertEquals(450.0, p.maxC); assertEquals(-20.0, p.minC)
        assertEquals(2, p.maxIndex); assertEquals(6, p.minIndex)
        assertEquals(470.0, p.deltaC)
        assertEquals(6, p.indexAt(6f / 9f)); assertEquals(0, p.indexAt(-1f)); assertEquals(9, p.indexAt(2f))
        assertEquals(100f, p.percent(9)); assertEquals(9f, p.distancePx(9))
    }

    @Test fun cacheResamplesOnlyWhenFrameGeometryOrRadiometryChange() {
        val cache = LineProfileCache()
        val raw = matrix(); val line = LineProbe(at(0, 3), at(9, 3))
        val first = cache.get(raw, w, h, line, "k1", c)
        assertSame(first, cache.get(raw, w, h, line, "k1", c)); assertEquals(1, cache.samples)
        // Sub-pixel drag that stays on the same end pixels: still a hit.
        cache.get(raw, w, h, LineProbe(NormPoint(0.02f, 3.4f / h), NormPoint(0.97f, 3.6f / h)), "k1", c); assertEquals(1, cache.samples)
        cache.get(raw, w, h, LineProbe(at(0, 3), at(8, 3)), "k1", c); assertEquals(2, cache.samples)   // geometry
        cache.get(raw, w, h, LineProbe(at(0, 3), at(8, 3)), "k2", c); assertEquals(3, cache.samples)   // radiometry
        cache.get(matrix(), w, h, LineProbe(at(0, 3), at(8, 3)), "k2", c); assertEquals(4, cache.samples) // new frame
        cache.get(matrix(), 5, 16, LineProbe(at(0, 3, 5, 16), at(4, 3, 5, 16)), "k2", c); assertEquals(5, cache.samples) // different sensor
    }

    @Test fun cacheReusesBuffersAndClearForcesAResample() {
        val cache = LineProfileCache(); val raw = matrix(); val line = LineProbe(at(0, 3), at(9, 3))
        val p = cache.get(raw, w, h, line, null, c); val buf = p.celsius; val rev = p.revision
        cache.get(matrix(), w, h, line, null, c)
        assertSame(buf, p.celsius) // same capacity -> same array, nothing allocated per frame
        assertEquals(rev + 1, p.revision)
        cache.clear(); val n = cache.samples
        cache.get(raw, w, h, line, null, c); assertEquals(n + 1, cache.samples)
    }

    @Test fun orientationRemapKeepsTheSamePhysicalPixels() {
        // For every old -> new orientation: a line drawn on the oldly oriented matrix, remapped, reads the very same native pixels on the
        // newly oriented matrix. Endpoints sit on pixel centres of the old display grid; horizontal / vertical / 45 degree lines are exact.
        val native = matrix()
        val orientations = Rotation.entries.flatMap { r -> listOf(false, true).flatMap { mh -> listOf(false, true).map { mv -> Orientation(r, mh, mv) } } }
        for (old in orientations) for (new in orientations) {
            val oldRaw = old.apply(native, w, h); val (ow, oh) = old.displaySize(w, h)
            val newRaw = new.apply(native, w, h); val (nw, nh) = new.displaySize(w, h)
            val lines = listOf(LineProbe(at(1, 2, ow, oh), at(ow - 2, 2, ow, oh)), LineProbe(at(3, 0, ow, oh), at(3, oh - 1, ow, oh)), LineProbe(at(1, 1, ow, oh), at(6, 6, ow, oh)))
            for (l in lines) {
                val a = LineProfile().also { it.fill(oldRaw, ow, oh, l, c) }
                val b = LineProfile().also { it.fill(newRaw, nw, nh, l.remapped(old, new), c) }
                assertEquals(a.count, b.count, "$old -> $new")
                // Same pixels, possibly walked in the opposite direction: compare as sorted value lists.
                assertEquals((0 until a.count).map { a.celsius[it] }.sorted(), (0 until b.count).map { b.celsius[it] }.sorted(), "$old -> $new")
            }
        }
    }

    @Test fun remapRoundTripsAndIdentityIsFree() {
        val l = LineProbe(NormPoint(0.1f, 0.2f), NormPoint(0.8f, 0.6f))
        assertSame(l, l.remapped(Orientation(), Orientation()))
        val o = Orientation(Rotation.R90, mirrorH = true)
        val back = l.remapped(Orientation(), o).remapped(o, Orientation())
        assertEquals(l.a.x, back.a.x, 1e-5f); assertEquals(l.a.y, back.a.y, 1e-5f)
        assertEquals(l.b.x, back.b.x, 1e-5f); assertEquals(l.b.y, back.b.y, 1e-5f)
        val r = l.remapped(Orientation(), Orientation(Rotation.R90)) // clockwise: (x, y) -> (1 - y, x)
        assertEquals(0.8f, r.a.x, 1e-5f); assertEquals(0.1f, r.a.y, 1e-5f)
    }

    @Test fun cursorProjectionAndHitTesting() {
        assertEquals(0.5f, LineGeometry.project(5f, 9f, 0f, 0f, 10f, 0f), 1e-6f)
        assertEquals(0f, LineGeometry.project(-3f, 0f, 0f, 0f, 10f, 0f)); assertEquals(1f, LineGeometry.project(99f, 0f, 0f, 0f, 10f, 0f))
        assertEquals(0f, LineGeometry.project(1f, 1f, 2f, 2f, 2f, 2f)) // degenerate segment
        assertEquals(4f, LineGeometry.distanceToSegment(5f, 4f, 0f, 0f, 10f, 0f), 1e-6f)
        assertEquals(5f, LineGeometry.distanceToSegment(13f, 4f, 0f, 0f, 10f, 0f), 1e-6f) // beyond the end: distance to the end point
    }

    @Test fun overlayVisibilityFollowsSpotsSpot2AndMediaExport() {
        val l = LineProbe(NormPoint(0f, 0f), NormPoint(1f, 1f))
        assertTrue(LineProbe.visible(l, showSpots = true, spot2Enabled = false))
        assertFalse(LineProbe.visible(null, true, false))
        assertFalse(LineProbe.visible(l, showSpots = false, spot2Enabled = false))
        assertFalse(LineProbe.visible(l, true, spot2Enabled = true))
        assertTrue(LineProbe.visible(l, true, false, MediaExportPlan.of(includeOverlays = true, showScaleBar = false)))
        assertFalse(LineProbe.visible(l, true, false, MediaExportPlan.of(includeOverlays = false, showScaleBar = true))) // clean export
    }

    @Test fun plotDocksClearOfHistogramAndHidesOnTinyScreens() {
        val land = assertNotNull(LinePlotDock.plan(900f, 500f, false, true, 62f, 92f, null))
        assertTrue(land.widthDp in 180f..320f); assertEquals(70f, land.bottomPadDp)
        val stacked = assertNotNull(LinePlotDock.plan(500f, 500f, false, true, 62f, 92f, 96f))
        assertEquals(70f + 96f + 6f, stacked.bottomPadDp)
        assertEquals(70f, assertNotNull(LinePlotDock.plan(1400f, 500f, false, true, 62f, 92f, 96f)).bottomPadDp) // side by side
        assertEquals(null, LinePlotDock.plan(900f, 200f, false, true, 62f, 92f, null))
    }

    @Test fun hoverCursorSnapsToSamplesAndRoundTrips() {
        val p = sample(matrix(), LineProbe(at(0, 3), at(9, 3)))
        for (i in 0 until p.count) assertEquals(i, p.indexAt(p.fractionOf(i))) // snapped cursor is stable: re-hovering the same sample writes nothing
        assertEquals(0f, p.fractionOf(-5)); assertEquals(1f, p.fractionOf(99))
        // Any hover fraction lands on the nearest sample, and snapping it is idempotent.
        for (f in listOf(0f, 0.04f, 0.5f, 0.97f, 1f)) { val i = p.indexAt(f); assertEquals(i, p.indexAt(p.fractionOf(i))) }
        assertEquals(0f, sample(matrix(), LineProbe(at(4, 4), at(4, 4))).fractionOf(0)) // single-sample line
    }

    @Test fun lookupsCountEveryCallSoHitsAreLookupsMinusResamples() {
        val cache = LineProfileCache(); val raw = matrix(); val line = LineProbe(at(0, 3), at(9, 3))
        repeat(5) { cache.get(raw, w, h, line, "k", c) }
        assertEquals(5, cache.lookups); assertEquals(1, cache.samples)
        cache.clear(); cache.get(raw, w, h, line, "k", c)
        assertEquals(6, cache.lookups); assertEquals(2, cache.samples)
    }
}
