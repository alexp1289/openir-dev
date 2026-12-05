package com.openir

import com.openir.core.CpuSuperRes
import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiStats
import com.openir.platform.PlatformCapabilities
import com.openir.settings.AppSettings
import com.openir.settings.SUPER_RES_FACTOR
import com.openir.settings.SuperResMode
import com.openir.settings.effective
import com.openir.settings.superResOutputSize
import com.openir.settings.superResSummary
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SuperResTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    // ---- mode state & capability gating -------------------------------------------------------------------------

    @Test fun defaultsToOffAndCapabilityDefaultsToUnsupported() {
        assertEquals(SuperResMode.OFF, AppSettings(MapSettings()).superResMode)
        assertFalse(PlatformCapabilities().supportsGpuSuperRes)
    }

    @Test fun transitionsBetweenAllModesWhenGpuSupported() {
        val s = AppSettings(MapSettings())
        for (from in SuperResMode.entries) for (to in SuperResMode.entries) {
            assertTrue(s.setSuperRes(from, true)); assertEquals(from, s.superResMode)
            assertTrue(s.setSuperRes(to, true), "$from -> $to"); assertEquals(to, s.superResMode)
        }
    }

    @Test fun gpuIsRejectedWhenUnsupportedAndStateIsUnchanged() {
        val s = AppSettings(MapSettings())
        assertFalse(s.setSuperRes(SuperResMode.GPU, supportsGpu = false))
        assertEquals(SuperResMode.OFF, s.superResMode)
        assertTrue(s.setSuperRes(SuperResMode.CPU, false))
        assertFalse(s.setSuperRes(SuperResMode.GPU, false))
        assertEquals(SuperResMode.CPU, s.superResMode)
        assertTrue(s.setSuperRes(SuperResMode.OFF, false))
        assertEquals(SuperResMode.OFF, s.superResMode)
    }

    @Test fun storedGpuDegradesToCpuOnUnsupportedDevices() {
        val store = MapSettings()
        val s = AppSettings(store)
        s.setSuperRes(SuperResMode.GPU, true)
        assertEquals(SuperResMode.GPU, AppSettings(store).superResMode) // persisted
        assertEquals(SuperResMode.CPU, s.effectiveSuperRes(supportsGpu = false))
        assertEquals(SuperResMode.GPU, s.effectiveSuperRes(supportsGpu = true))
        assertEquals(SuperResMode.OFF, SuperResMode.OFF.effective(false))
    }

    @Test fun selectorCopyMatchesTheSpec() {
        assertEquals("Native sensor resolution", SuperResMode.OFF.subtitle(true))
        assertEquals("Standard 2× upscaling (compatible with all devices)", SuperResMode.CPU.subtitle(false))
        assertEquals("Sharpest 2× edge reconstruction with lower CPU load", SuperResMode.GPU.subtitle(true))
        assertEquals("Unavailable on this device (requires Android 13+ GPU shaders)", SuperResMode.GPU.subtitle(false))
        assertEquals("GPU (Recommended)", SuperResMode.GPU.optionLabel(true))
        assertEquals("GPU", SuperResMode.GPU.optionLabel(false))
        assertTrue(SuperResMode.OFF.isSelectable(false) && SuperResMode.CPU.isSelectable(false))
        assertFalse(SuperResMode.GPU.isSelectable(false)); assertTrue(SuperResMode.GPU.isSelectable(true))
    }

    // ---- CPU pipeline ---------------------------------------------------------------------------------------------

    @Test fun upscalesTwoXAndPreservesFlatColour() {
        val up = CpuSuperRes()
        val src = IntArray(8 * 6) { argb(200, 80, 10) }
        val out = up.upscale(src, 8, 6)
        assertEquals(8 * 6 * SUPER_RES_FACTOR * SUPER_RES_FACTOR, out.size)
        assertEquals(16, up.outWidth); assertEquals(12, up.outHeight)
        assertTrue(out.all { it == argb(200, 80, 10) })
    }

    @Test fun neverOvershootsSourceRangeAndDoesNotMutateSource() {
        val w = 16; val h = 12
        val src = IntArray(w * h) { i -> if ((i % w) < w / 2) argb(10, 20, 30) else argb(240, 230, 220) } // hard vertical edge
        val copy = src.copyOf()
        val out = CpuSuperRes().upscale(src, w, h)
        assertContentEquals(copy, src)
        for (p in out) {
            for (sh in intArrayOf(16, 8, 0)) {
                val v = (p shr sh) and 0xFF
                assertTrue(v in 10..240, "channel $v escaped the source range (ringing)")
            }
            assertEquals(0xFF, p ushr 24)
        }
    }

    @Test fun reusesBuffersFrameAfterFrameAndReallocatesOnlyWhenSizeChanges() {
        val up = CpuSuperRes()
        val a = IntArray(16 * 12) { argb(it % 256, 0, 0) }
        val first = up.upscale(a, 16, 12)
        val allocs = up.allocations
        repeat(50) { assertSame(first, up.upscale(a, 16, 12)) }
        assertEquals(allocs, up.allocations)
        // Hot-swap to a different sensor re-sizes the working buffers exactly once.
        val b = IntArray(10 * 8)
        val other = up.upscale(b, 10, 8)
        assertNotSame(first, other); assertEquals(20 * 16, other.size); assertEquals(allocs + 1, up.allocations)
        assertSame(other, up.upscale(b, 10, 8)); assertEquals(allocs + 1, up.allocations)
    }

    // ---- radiometry untouched -------------------------------------------------------------------------------------

    @Test fun spotAndRoiReadingsAreIdenticalInEveryMode() {
        val w = 16; val h = 12
        val raw = IntArray(w * h) { 7000 + (it * 37) % 900 }
        val rawCopy = raw.copyOf()
        val c = { r: Int -> r / 64.0 - 273.15 }
        val box = RoiBox(NormPoint(0.2f, 0.2f), NormPoint(0.8f, 0.7f))
        fun readings() = RoiStats.measure(raw, w, h, box, c).let { listOf(it.minC, it.maxC, it.avgC, it.pixels.toDouble()) } +
            NormPoint(0.5f, 0.5f).pixel(w, h).let { (x, y) -> listOf(c(raw[y * w + x])) }
        val baseline = readings()
        val up = CpuSuperRes(); val s = AppSettings(MapSettings())
        for (m in SuperResMode.entries) {
            s.setSuperRes(m, true)
            if (m == SuperResMode.CPU) up.upscale(IntArray(w * h) { argb(raw[it] % 256, 0, 0) }, w, h)
            assertEquals(baseline, readings(), "readings changed in $m")
            assertContentEquals(rawCopy, raw)
        }
    }

    // ---- resolution-agnostic sizing & labels ---------------------------------------------------------------------

    private val sensors = listOf(160 to 120, 256 to 192, 384 to 288)

    @Test fun outputIsExactlyTwoXForEverySensorAndHotSwapResizes() {
        val up = CpuSuperRes()
        for ((w, h) in sensors) {
            val out = up.upscale(IntArray(w * h) { argb(it % 256, 40, 90) }, w, h)
            assertEquals(w * 2, up.outWidth); assertEquals(h * 2, up.outHeight)
            assertEquals(w * 2 * h * 2, out.size)
            assertEquals(w * 2 to h * 2, superResOutputSize(w, h))
        }
        assertEquals(sensors.size, up.allocations) // one reallocation per distinct sensor, none within a sensor
    }

    @Test fun liveSummaryFollowsTheActiveFrame() {
        assertEquals("Off", superResSummary(SuperResMode.OFF, 256, 192))
        assertEquals("GPU · 256×192 → 512×384", superResSummary(SuperResMode.GPU, 256, 192))
        assertEquals("CPU · 160×120 → 320×240", superResSummary(SuperResMode.CPU, 160, 120))
        assertEquals("CPU · 384×288 → 768×576", superResSummary(SuperResMode.CPU, 384, 288))
        assertEquals("CPU", superResSummary(SuperResMode.CPU, null, null)) // no frame yet
    }

    @Test fun noHardcodedResolutionInSelectorCopy() {
        for (supported in listOf(true, false)) for (m in SuperResMode.entries) {
            val text = m.label + m.optionLabel(supported) + m.subtitle(supported)
            assertFalse(text.contains("512") || text.contains("384") || text.contains("256") || text.contains("192"), text)
        }
    }
}
