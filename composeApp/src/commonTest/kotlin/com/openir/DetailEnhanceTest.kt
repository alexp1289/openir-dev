package com.openir

import com.openir.core.CpuDetailEnhancer
import com.openir.core.DetailEnhance
import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiStats
import com.openir.settings.AppSettings
import com.openir.platform.GpuShaderSources
import com.openir.settings.DdeMode
import com.openir.settings.SuperResMode
import com.openir.ui.DDE_SUBTITLE
import com.openir.ui.displaySummary
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetailEnhanceTest {
    private val w = 24; private val h = 16
    private val lo = 7000; private val hi = 8000
    // Low-contrast texture plus one very hot block (a hot spot with hard edges).
    private val raw = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        if (x in 18..21 && y in 4..8) 9000 else 7400 + ((x * 7 + y * 13) % 9) * 6
    }

    @Test fun zeroPercentIsIdentity() {
        val out = IntArray(w * h)
        CpuDetailEnhancer().enhance(raw, w, h, lo, hi, 0f, out)
        assertContentEquals(raw, out)
        val s = AppSettings(MapSettings())
        assertEquals(DdeMode.OFF, s.ddeMode) // Off by default
        assertEquals(35, s.ddeStrengthPercent)
    }

    @Test fun outputStaysInsideTheDisplayRangeAtEveryStrength() {
        val e = CpuDetailEnhancer(); val out = IntArray(w * h)
        for (p in 5..100 step 5) {
            e.enhance(raw, w, h, lo, hi, DetailEnhance.strengthOf(p), out)
            assertTrue(out.all { it in lo..hi }, "out of range at $p%")
        }
    }

    @Test fun enhancesLowContrastDetailButNotHotSpotEdges() {
        val out = IntArray(w * h)
        CpuDetailEnhancer().enhance(raw, w, h, lo, hi, 0.4f, out)
        fun spread(a: IntArray) = (0 until w * h).filter { it % w < 12 }.let { ix -> ix.maxOf { a[it] } - ix.minOf { a[it] } }
        assertTrue(spread(out) > spread(raw), "texture contrast should increase")
        // The hot block is already clipped at the top of the range and stays there (no ringing around it).
        assertTrue((4..8).all { y -> (18..21).all { x -> out[y * w + x] == hi } })
    }

    @Test fun reusesBufferAndReallocatesOnlyOnSizeChange() {
        val e = CpuDetailEnhancer(); val out = IntArray(w * h)
        repeat(30) { e.enhance(raw, w, h, lo, hi, 0.7f, out) }
        assertEquals(1, e.allocations)
        e.enhance(IntArray(10 * 8), 10, 8, lo, hi, 0.7f, IntArray(80))
        assertEquals(2, e.allocations)
    }

    @Test fun sliderGridAndSettingsPersist() {
        assertEquals(listOf(0, 5, 50, 100, 100, 0), listOf(0, 4, 52, 98, 250, -30).map { DetailEnhance.snapPercent(it) })
        val store = MapSettings()
        val s = AppSettings(store); s.setDdeStrength(37)
        assertEquals(35, s.ddeStrengthPercent) // snaps to the 5 % grid
        assertEquals(0.35f, s.ddeStrength)
        s.setDdeMode(DdeMode.CPU, supportsGpu = false)
        assertEquals(DdeMode.CPU, AppSettings(store).ddeMode); assertEquals(35, AppSettings(store).ddeStrengthPercent)
    }

    @Test fun turningDdeOnFromZeroStartsAtDefaultStrength() {
        val s = AppSettings(MapSettings()); s.setDdeStrength(0)
        assertTrue(s.setDdeMode(DdeMode.CPU, false)); assertEquals(35, s.ddeStrengthPercent)
    }

    @Test fun gpuDdeIsGatedBySupportsGpuShaders() {
        val s = AppSettings(MapSettings())
        assertFalse(s.setDdeMode(DdeMode.GPU, supportsGpu = false)); assertEquals(DdeMode.OFF, s.ddeMode)
        assertTrue(s.setDdeMode(DdeMode.GPU, supportsGpu = true)); assertEquals(DdeMode.GPU, s.ddeMode)
        assertEquals(DdeMode.CPU, s.effectiveDdeMode(false)); assertEquals(DdeMode.GPU, s.effectiveDdeMode(true))
        assertTrue(s.setDdeMode(DdeMode.OFF, false)); assertTrue(s.setDdeMode(DdeMode.CPU, false))
        assertEquals("GPU (Recommended)", DdeMode.GPU.optionLabel(true)); assertEquals("GPU", DdeMode.GPU.optionLabel(false))
        assertEquals("Unavailable on this device", DdeMode.GPU.subtitle(false))
        assertTrue(DdeMode.OFF.isSelectable(false) && DdeMode.CPU.isSelectable(false) && !DdeMode.GPU.isSelectable(false))
    }

    @Test fun spotAndRoiReadingsUnchangedWhileDdeIsActive() {
        val copy = raw.copyOf()
        val c = { r: Int -> r / 64.0 - 273.15 }
        val box = RoiBox(NormPoint(0.1f, 0.1f), NormPoint(0.9f, 0.9f))
        fun readings() = RoiStats.measure(raw, w, h, box, c).let { listOf(it.minC, it.maxC, it.avgC) } +
            NormPoint(0.5f, 0.5f).pixel(w, h).let { (x, y) -> c(raw[y * w + x]) }
        val before = readings()
        CpuDetailEnhancer().enhance(raw, w, h, lo, hi, 1f, IntArray(w * h)) // display-only copy
        assertEquals(before, readings()); assertContentEquals(copy, raw)
    }

    @Test fun summaryShowsDdeOnlyWhenActive() {
        val s = AppSettings(MapSettings())
        assertTrue(!displaySummary(s, SuperResMode.OFF).contains("DDE"))
        s.setDdeStrength(40)
        assertTrue(!displaySummary(s, SuperResMode.OFF, null, null, DdeMode.OFF).contains("DDE"))
        assertTrue(displaySummary(s, SuperResMode.OFF, null, null, DdeMode.GPU).contains("DDE GPU · 40%"))
    }

    @Test fun subtitleMatchesTheSpec() {
        assertEquals("Boosts subtle trace and component contrast without affecting spot or ROI temperatures", DDE_SUBTITLE)
    }

    @Test fun cpuEngineHandlesEverySensorSizeWithOneBufferEach() {
        val e = CpuDetailEnhancer()
        for ((sw, sh) in listOf(160 to 120, 256 to 192, 384 to 288)) {
            val src = IntArray(sw * sh) { 7000 + (it * 31) % 800 }; val out = IntArray(sw * sh)
            repeat(3) { e.enhance(src, sw, sh, lo, hi, 0.35f, out) }
            assertTrue(out.all { it in lo..hi })
        }
        assertEquals(3, e.allocations)
    }

    @Test fun sharedShaderSourcesAreSensorAgnostic() {
        for (src in listOf(GpuShaderSources.EASU, GpuShaderSources.RCAS, GpuShaderSources.DDE, GpuShaderSources.PRESENT)) {
            assertTrue("uniform shader src" in src && "half4 main(float2" in src)
            assertTrue(listOf("256", "192", "160", "120", "512", "384").none { it in src }, "sensor size hardcoded in shader")
        }
    }
}
