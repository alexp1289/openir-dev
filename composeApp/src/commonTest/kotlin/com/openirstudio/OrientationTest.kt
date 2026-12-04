package com.openirstudio

import com.openirstudio.core.Orientation
import com.openirstudio.core.Rotation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrientationTest {
    private val all = Rotation.entries.flatMap { r -> listOf(false, true).flatMap { h -> listOf(false, true).map { v -> Orientation(r, h, v) } } }
    private val w = 5; private val h = 3  // deliberately non-square

    @Test fun displaySizeSwapsOnlyFor90And270() {
        assertEquals(5 to 3, Orientation(Rotation.R0).displaySize(w, h)); assertEquals(3 to 5, Orientation(Rotation.R90).displaySize(w, h))
        assertEquals(5 to 3, Orientation(Rotation.R180).displaySize(w, h)); assertEquals(3 to 5, Orientation(Rotation.R270).displaySize(w, h))
    }

    @Test fun pixelMappingIsABijectionAndRoundTrips() = all.forEach { o ->
        val (dw, dh) = o.displaySize(w, h); val seen = HashSet<Pair<Int, Int>>()
        for (y in 0 until h) for (x in 0 until w) {
            val (dx, dy) = o.toDisplay(x, y, w, h)
            assertTrue(dx in 0 until dw && dy in 0 until dh, "$o ($x,$y) -> ($dx,$dy) outside $dw x $dh")
            assertTrue(seen.add(dx to dy), "$o maps two pixels to ($dx,$dy)")
            assertEquals(x to y, o.toNative(dx, dy, w, h), "$o inverse of ($x,$y)")
        }
    }

    @Test fun rotation90ClockwiseMovesTopLeftToTopRight() {
        val o = Orientation(Rotation.R90)
        assertEquals(h - 1 to 0, o.toDisplay(0, 0, w, h))            // top-left -> top-right
        assertEquals(h - 1 to w - 1, o.toDisplay(w - 1, 0, w, h))    // top-right -> bottom-right
        assertEquals(0 to 0, o.toDisplay(0, h - 1, w, h))            // bottom-left -> top-left
    }

    @Test fun mirrorsFlipTheirAxis() {
        assertEquals(w - 1 to 0, Orientation(mirrorH = true).toDisplay(0, 0, w, h))
        assertEquals(0 to h - 1, Orientation(mirrorV = true).toDisplay(0, 0, w, h))
    }

    @Test fun applyMovesEveryValueToItsMappedPixel() = all.forEach { o ->
        val src = IntArray(w * h) { it }
        val out = o.apply(src, w, h); val (dw, _) = o.displaySize(w, h)
        for (y in 0 until h) for (x in 0 until w) { val (dx, dy) = o.toDisplay(x, y, w, h); assertEquals(src[y * w + x], out[dy * dw + dx], "$o") }
    }

    @Test fun fourQuarterTurnsAreIdentity() {
        val src = IntArray(w * h) { it * 7 }
        var cur = src; var cw = w; var ch = h
        repeat(4) { cur = Orientation(Rotation.R90).apply(cur, cw, ch).also { val s = Orientation(Rotation.R90).displaySize(cw, ch); cw = s.first; ch = s.second } }
        assertEquals(src.toList(), cur.toList()); assertEquals(w to h, cw to ch)
    }

    @Test fun normalizedMappingMatchesPixelMappingAtPixelCentres() = all.forEach { o ->
        val (dw, dh) = o.displaySize(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val (nx, ny) = o.toDisplayNormalized((x + 0.5f) / w, (y + 0.5f) / h)
            val (dx, dy) = o.toDisplay(x, y, w, h)
            assertEquals(dx, (nx * dw).toInt(), "$o x"); assertEquals(dy, (ny * dh).toInt(), "$o y")
            val (bx, by) = o.toNativeNormalized(nx, ny)
            assertEquals((x + 0.5f) / w, bx, 1e-5f); assertEquals((y + 0.5f) / h, by, 1e-5f)
        }
    }

    @Test fun remappingASpotKeepsItOnTheSamePhysicalPoint() = all.forEach { from -> all.forEach { to ->
        for (y in 0 until h) for (x in 0 until w) {
            val (fx, fy) = from.toDisplay(x, y, w, h)
            val (tx, ty) = from.remapPixel(fx, fy, w, h, to)
            assertEquals(to.toDisplay(x, y, w, h), tx to ty, "$from -> $to")
        }
    } }

    @Test fun transposedProfileSwapsDimensionsButKeepsIdentityAndEquation() {
        val p = com.openirstudio.device.thermalmaster.p3.ThermalMasterP3.profile; val t = p.transposed()
        assertEquals(p.height, t.width); assertEquals(p.width, t.height); assertEquals(p.id, t.id)
        assertEquals(p.rawToCelsius(19200, com.openirstudio.device.GainMode.HIGH), t.rawToCelsius(19200, com.openirstudio.device.GainMode.HIGH))
    }
}
