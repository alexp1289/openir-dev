package com.openir

import com.openir.core.CutRawMemo
import com.openir.core.HistogramBuffer
import com.openir.core.HistogramCache
import com.openir.core.HistogramColors
import com.openir.core.HistogramConfig
import com.openir.core.HistogramCuts
import com.openir.core.HistogramDock
import com.openir.core.HistogramEngine
import com.openir.core.HistogramMarkerKind
import com.openir.core.HistogramMarkers
import com.openir.core.HistogramRange
import com.openir.core.HistogramScale
import com.openir.core.HistogramTicks
import com.openir.core.Isotherm
import com.openir.core.IsothermMode
import com.openir.core.Palette
import com.openir.core.TempUnit
import com.openir.device.CameraCapabilities
import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Vendor-neutral fake: HIGH = raw/64 - 273.15 (-20..150 C), LOW = raw/16 - 273.15 (0..550 C), so the two gains map differently. */
private val FakeProfile = CameraDeviceProfile(
    id = "fake-hist", displayName = "Fake", manufacturer = "Acme", driverName = "Fake", protocolName = "Fake",
    vendorId = 1, productId = 1, width = 16, height = 12, nativeFps = 25,
    gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities.Minimal, isSimulated = false, autoNucIntervalSeconds = null,
    highGainRange = -20.0..150.0, lowGainRange = 0.0..550.0,
    factoryRawToCelsius = { raw, g -> if (g == GainMode.HIGH) raw / 64.0 - 273.15 else raw / 16.0 - 273.15 },
)

private fun cache(raw: IntArray, lo: Int, hi: Int, bins: Int = 64, serial: Long = 1, gain: GainMode = GainMode.HIGH, cam: String = "c", denoise: Int = 1) =
    HistogramCache().also { it.update(raw, cam, gain, serial, denoise, bins, lo, hi) }

class HistogramBinningTest {
    @Test fun countsEveryPixelExactlyOnce() {
        val raw = IntArray(1000) { 1000 + it } // 1000..1999, uniform
        val b = cache(raw, 1000, 1999, bins = 100).current
        assertEquals(1000, b.total)
        assertEquals(1000, (0 until b.bins).sumOf { b.counts[it] })
        for (i in 0 until b.bins) assertEquals(10, b.counts[i], "bin $i") // 1000 values / 100 bins
        assertEquals(10, b.peak)
    }

    @Test fun skewedDataLandsInTheRightBins() {
        val raw = IntArray(100) { if (it < 90) 5000 else 5063 } // 90 low, 10 at the very top of a 5000..5063 domain
        val b = cache(raw, 5000, 5063).current // 64 raw values / 64 bins: one raw per bin
        assertEquals(90, b.counts[0]); assertEquals(10, b.counts[63]); assertEquals(90, b.peak)
        assertEquals(0, b.counts[1])
    }

    @Test fun binEdgesAreConsistentWithBinOf() {
        for ((lo, hi, bins) in listOf(Triple(0, 63, 64), Triple(100, 5000, 96), Triple(20000, 20001, 128), Triple(7, 1000, 100))) {
            val b = cache(IntArray(4) { lo }, lo, hi, bins = bins).current
            assertEquals(lo, b.edgeRaw(0)); assertEquals(hi + 1, b.edgeRaw(bins))
            for (i in 0 until bins) {
                val first = b.edgeRaw(i); val next = b.edgeRaw(i + 1)
                if (next > first) { // narrow domains leave some bins empty
                    assertEquals(i, b.binOf(first), "first of bin $i ($lo..$hi/$bins)")
                    assertEquals(i, b.binOf(next - 1), "last of bin $i ($lo..$hi/$bins)")
                }
            }
        }
    }

    @Test fun outOfDomainValuesClampToTheEndBins() {
        val b = cache(intArrayOf(0, 100, 10000), 1000, 2000).current
        assertEquals(2, b.counts[0]); assertEquals(1, b.counts[63])
    }

    @Test fun binCountIsClampedTo64To128AndStaysStable() {
        assertEquals(64, HistogramConfig.binsFor(40f)); assertEquals(128, HistogramConfig.binsFor(900f))
        for (w in 60..400) { val n = HistogramConfig.binsFor(w.toFloat()); assertTrue(n in 64..128 && n % 16 == 0, "w=$w n=$n") }
        assertEquals(HistogramConfig.binsFor(200f), HistogramConfig.binsFor(203f)) // small resizes do not change the key
    }

    @Test fun domainCoversDataAndSpanAndIsNeverEmpty() {
        assertEquals(100..900, HistogramRange.of(200, 800, 100, 900))
        assertEquals(100..900, HistogramRange.of(100, 900, 400, 500))
        assertEquals(500..501, HistogramRange.of(500, 500, 500, 500))
        assertEquals(300..700, HistogramRange.of(300, 700, 700, 300)) // swapped span ends are tolerated
    }

    @Test fun scaleLinearAndLog() {
        assertEquals(0f, HistogramScale.fraction(0, 100, false)); assertEquals(0f, HistogramScale.fraction(5, 0, true))
        assertEquals(0.5f, HistogramScale.fraction(50, 100, false), 1e-6f)
        assertEquals(1f, HistogramScale.fraction(100, 100, true), 1e-6f)
        assertTrue(HistogramScale.fraction(2, 10000, true) > 0.07f && HistogramScale.fraction(2, 10000, false) < 0.001f) // log lifts small bins
        assertTrue(HistogramScale.fraction(10, 100, true) < HistogramScale.fraction(50, 100, true)) // still monotonic
    }

    @Test fun barColoursFollowThePaletteAndItsInversion() {
        val b = cache(IntArray(4) { 100 }, 100, 1000).current
        val normal = IntArray(128); val inverted = IntArray(128)
        HistogramColors.fill(b, 100, 1000, Palette.IRONBOW.table(false), normal)
        HistogramColors.fill(b, 100, 1000, Palette.IRONBOW.table(true), inverted)
        // Bar colour = LUT entry of the bin's centre raw value: bin 0 centres at raw 107 -> index 1, the top bin at raw 993 -> index 253.
        assertEquals(Palette.IRONBOW.table(false)[1], normal[0]); assertEquals(Palette.IRONBOW.table(true)[1], inverted[0])
        assertEquals(Palette.IRONBOW.table(false)[253], normal[63]) // centre of the top bin sits at 253/255 of the span
        assertTrue(normal[0] != inverted[0])
    }

    @Test fun markerOutlineContrastsWithTheMarkerColour() {
        assertEquals(0xFFFFFFFF.toInt(), HistogramColors.contrast(0xFF000000.toInt()))
        assertEquals(0xFF000000.toInt(), HistogramColors.contrast(0xFFFFFFFF.toInt()))
    }
}

class HistogramCacheTest {
    private val raw = IntArray(50) { 2000 + it }

    @Test fun identicalKeyDoesNoWorkAndReturnsTheSameBuffer() {
        val c = HistogramCache()
        val first = c.update(raw, "c", GainMode.HIGH, 7, 1, 64, 2000, 2049)
        val again = c.update(raw, "c", GainMode.HIGH, 7, 1, 64, 2000, 2049)
        assertSame(first, again); assertEquals(1, c.computations)
    }

    @Test fun everyKeyFieldInvalidates() {
        val c = HistogramCache(); var n = 0
        fun up(cam: String = "c", g: GainMode = GainMode.HIGH, s: Long = 7, d: Int = 1, bins: Int = 64, lo: Int = 2000, hi: Int = 2049) { c.update(raw, cam, g, s, d, bins, lo, hi); n++; assertEquals(n, c.computations) }
        up()
        up(s = 8); up(s = 8, g = GainMode.LOW); up(s = 8, g = GainMode.LOW, cam = "other")
        up(s = 8, g = GainMode.LOW, cam = "other", d = 4); up(s = 8, g = GainMode.LOW, cam = "other", d = 4, bins = 96)
        up(s = 8, g = GainMode.LOW, cam = "other", d = 4, bins = 96, lo = 1990); up(s = 8, g = GainMode.LOW, cam = "other", d = 4, bins = 96, lo = 1990, hi = 2060)
    }

    @Test fun publishedBufferIsNeverRewrittenByTheNextUpdate() {
        val c = HistogramCache()
        val a = c.update(raw, "c", GainMode.HIGH, 1, 1, 64, 2000, 2049)
        val snapshot = a.counts.copyOf(); val serial = a.serial
        val b = c.update(IntArray(10) { 2049 }, "c", GainMode.HIGH, 2, 1, 64, 2000, 2049)
        assertNotSame(a, b)
        assertEquals(serial, a.serial); assertTrue(snapshot.contentEquals(a.counts)) // a reader still on the old result sees it intact
        assertSame(a, c.update(raw, "c", GainMode.HIGH, 3, 1, 64, 2000, 2049)) // the two buffers alternate: no new arrays, ever
    }

    @Test fun invalidateForcesARecompute() {
        val c = HistogramCache(); c.update(raw, "c", GainMode.HIGH, 7, 1, 64, 2000, 2049)
        c.invalidate()
        c.update(raw, "c", GainMode.HIGH, 7, 1, 64, 2000, 2049)
        assertEquals(2, c.computations)
    }
}

class HistogramTicksTest {
    private val g = GainMode.HIGH
    private fun buf(lo: Int, hi: Int, gain: GainMode = g): HistogramBuffer = cache(intArrayOf(lo, hi), lo, hi, bins = 64, gain = gain).current
    private fun ticks(b: HistogramBuffer, unit: TempUnit, decimals: Int = 2, gain: GainMode = g, count: Int = 5) =
        HistogramTicks.compute(b, count, FakeProfile, gain, { FakeProfile.rawToCelsius(it, gain) }, unit, decimals)

    @Test fun ticksSitOnBinEdgesLeftToRight() {
        val b = buf(19200, 19200 + 639)
        val t = ticks(b, TempUnit.CELSIUS)
        assertEquals(5, t.size)
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f), t.map { it.fraction })
        assertEquals(b.edgeRaw(0), t[0].raw); assertEquals(b.edgeRaw(32), t[2].raw); assertEquals(b.hi, t[4].raw)
        assertTrue(t.zipWithNext().all { (p, n) -> n.celsius > p.celsius })
    }

    @Test fun celsiusFahrenheitKelvinFormatting() {
        val b = buf(19200, 19200 + 639) // first edge raw 19200 -> 300.00 K = 26.85 C = 80.33 F
        assertEquals("26.85", ticks(b, TempUnit.CELSIUS).first().label)
        assertEquals("80.33", ticks(b, TempUnit.FAHRENHEIT).first().label)
        assertEquals("300.00", ticks(b, TempUnit.KELVIN).first().label)
        assertTrue(ticks(b, TempUnit.CELSIUS).last().label.endsWith("°C"))
        assertTrue(ticks(b, TempUnit.FAHRENHEIT).last().label.endsWith("°F"))
        assertTrue(ticks(b, TempUnit.KELVIN).last().label.endsWith(" K"))
        assertFalse(ticks(b, TempUnit.CELSIUS).first().label.contains("°"))
        assertEquals("27", ticks(b, TempUnit.CELSIUS, decimals = 0).first().label)
        assertEquals("°F", HistogramTicks.unitLabel(TempUnit.FAHRENHEIT))
    }

    @Test fun eachGainUsesItsOwnRawToCelsius() {
        val hi = ticks(buf(19200, 19839, GainMode.HIGH), TempUnit.CELSIUS, gain = GainMode.HIGH).first()
        val lo = ticks(buf(8000, 8639, GainMode.LOW), TempUnit.CELSIUS, gain = GainMode.LOW).first()
        assertEquals(26.85, hi.celsius, 1e-9)   // 19200 / 64 - 273.15
        assertEquals(226.85, lo.celsius, 1e-9)  // 8000 / 16 - 273.15
        // The same raw word is out of range for the other gain, so it is not labelled there.
        assertTrue(ticks(buf(8000, 8639, GainMode.HIGH), TempUnit.CELSIUS, gain = GainMode.HIGH).isEmpty())
    }

    @Test fun edgesOutsideTheProfileRangeAreNotLabelled() {
        // 16000 -> -23.15 C (below HIGH's -20), 30000 -> 195.6 C (above 150): the two end ticks drop, the in-range ones stay.
        val t = ticks(buf(16000, 30000), TempUnit.CELSIUS)
        assertTrue(t.isNotEmpty() && t.size < 5)
        assertTrue(t.all { FakeProfile.rawToCelsius(it.raw, g) in FakeProfile.rangeCelsius(g) })
        assertTrue(t.none { it.raw == 16000 } && t.none { it.raw == 30000 })
    }

    @Test fun emptyBufferGivesNoTicks() = assertTrue(HistogramTicks.compute(HistogramBuffer(), 5, FakeProfile, g, { 0.0 }, TempUnit.CELSIUS, 1).isEmpty())
}

class HistogramMarkersTest {
    private val g = GainMode.HIGH
    private val celsiusOf = { r: Int -> FakeProfile.rawToCelsius(r, g) }
    private val b = cache(intArrayOf(18000, 21000), 18000, 21000, bins = 100).current

    @Test fun spanMarkersMapLinearlyAcrossTheDomain() {
        val m = HistogramMarkers.compute(b, HistogramCuts(18000, 20000, null, null, null))
        assertEquals(listOf(HistogramMarkerKind.SPAN_LO, HistogramMarkerKind.SPAN_HI), m.map { it.kind })
        assertEquals(0f, m[0].fraction, 1e-6f); assertEquals((20000 - 18000) / 3001f, m[1].fraction, 1e-6f)
        assertTrue(m.all { it.offScale == 0 })
    }

    @Test fun isothermAndAlarmMarkersUseTheSameCutsAsTheImage() {
        val isoCut = Isotherm.cutRaw(IsothermMode.ABOVE, 40.0, celsiusOf)
        assertTrue(celsiusOf(isoCut) >= 40.0 && celsiusOf(isoCut - 1) < 40.0)
        val lowCut = Isotherm.cutRaw(IsothermMode.BELOW, 30.0, celsiusOf) // pixels < cut are <= 30 C
        assertTrue(celsiusOf(lowCut - 1) <= 30.0 && celsiusOf(lowCut) > 30.0)
        val m = HistogramMarkers.compute(b, HistogramCuts(18000, 20000, isoCut, isoCut, lowCut)).associateBy { it.kind }
        assertEquals(isoCut, m.getValue(HistogramMarkerKind.ISOTHERM).raw)
        assertEquals(b.fractionOf(isoCut), m.getValue(HistogramMarkerKind.ISOTHERM).fraction, 1e-6f)
        assertEquals(lowCut, m.getValue(HistogramMarkerKind.ALARM_LOW).raw)
        assertEquals(isoCut, m.getValue(HistogramMarkerKind.ALARM_HIGH).raw)
        assertEquals(5, m.size)
    }

    @Test fun disabledFeaturesProduceNoMarkers() {
        assertEquals(2, HistogramMarkers.compute(b, HistogramCuts(18000, 20000, null, null, null)).size)
    }

    @Test fun thresholdsOutsideThePlotClampAndAreFlagged() {
        val m = HistogramMarkers.compute(b, HistogramCuts(18000, 20000, 25000, 100, 18000)).associateBy { it.kind }
        assertEquals(1, m.getValue(HistogramMarkerKind.ISOTHERM).offScale); assertEquals(1f, m.getValue(HistogramMarkerKind.ISOTHERM).fraction)
        assertEquals(-1, m.getValue(HistogramMarkerKind.ALARM_HIGH).offScale); assertEquals(0f, m.getValue(HistogramMarkerKind.ALARM_HIGH).fraction)
        assertEquals(0, m.getValue(HistogramMarkerKind.ALARM_LOW).offScale)
    }

    @Test fun cutMemoSearchesOnlyWhenItsInputsChange() {
        var calls = 0
        val f = { r: Int -> calls++; celsiusOf(r) }
        val memo = CutRawMemo()
        val first = memo.get(IsothermMode.ABOVE, 40.0, "k1", f); val used = calls
        assertTrue(used > 0)
        repeat(50) { assertEquals(first, memo.get(IsothermMode.ABOVE, 40.0, "k1", f)) }
        assertEquals(used, calls) // 50 frames, zero extra radiometry
        memo.get(IsothermMode.ABOVE, 41.0, "k1", f); assertTrue(calls > used)
        val c2 = calls; memo.get(IsothermMode.ABOVE, 41.0, "k2", f); assertTrue(calls > c2) // calibration / emissivity changed
        val c3 = calls; memo.get(IsothermMode.BELOW, 41.0, "k2", f); assertTrue(calls > c3)
    }
}

class HistogramDockTest {
    @Test fun landscapeCentresAboveTheBottomBar() {
        val p = assertNotNull(HistogramDock.plan(800f, 400f, portrait = false, scaleBarShown = true, barHeightDp = 62f, shutterBlockDp = 92f))
        assertEquals(240f, p.widthDp, 1e-3f); assertEquals(70f, p.bottomPadDp); assertEquals(0f, p.endPadDp); assertEquals(96f, p.heightDp)
    }

    @Test fun landscapeWidthIsClamped() {
        assertEquals(160f, HistogramDock.plan(480f, 400f, false, true, 62f, 92f)!!.widthDp)
        assertEquals(300f, HistogramDock.plan(2000f, 900f, false, true, 62f, 92f)!!.widthDp)
    }

    @Test fun portraitSitsAboveTheShutterAndLeavesTheScaleBarRail() {
        val p = assertNotNull(HistogramDock.plan(360f, 720f, portrait = true, scaleBarShown = true, barHeightDp = 108f, shutterBlockDp = 92f))
        assertEquals(108f + 8f + 92f + 6f, p.bottomPadDp); assertEquals(HistogramDock.SCALE_BAR_RESERVE_DP, p.endPadDp)
        assertTrue(p.widthDp + p.endPadDp <= 360f)
        val noBar = HistogramDock.plan(360f, 720f, true, false, 108f, 92f)!!
        assertEquals(0f, noBar.endPadDp); assertEquals(352f, noBar.widthDp)
    }

    @Test fun smallWindowsDropThePanelInsteadOfCrowdingTheHud() {
        assertNull(HistogramDock.plan(800f, 260f, false, true, 62f, 92f))   // short landscape phone
        assertNull(HistogramDock.plan(260f, 720f, true, true, 108f, 92f))   // narrow window: <160 dp left of the scale bar
        assertNull(HistogramDock.plan(360f, 480f, true, true, 108f, 92f))   // short portrait: would cover the image
    }

    @Test fun neverOverlapsTheHudRegionsItIsGivenAndFitsInsideTheBox() {
        for (w in listOf(360f, 411f, 600f, 800f, 1280f)) for (h in listOf(300f, 360f, 640f, 800f, 1000f)) for (portrait in listOf(true, false)) {
            val p = HistogramDock.plan(w, h, portrait, true, if (portrait) 108f else 62f, 92f) ?: continue
            assertTrue(p.widthDp + p.endPadDp <= w + 0.001f, "w=$w h=$h")
            assertTrue(p.bottomPadDp + p.heightDp <= h, "w=$w h=$h")
        }
    }
}

/** Runs queued work only when told to, so "not on the caller's thread" and "skips under load" are deterministic. */
private class QueueDispatcher : CoroutineDispatcher() {
    private val q = ArrayDeque<Runnable>()
    val pending get() = q.size
    override fun dispatch(context: CoroutineContext, block: Runnable) { q.addLast(block) }
    fun runAll() { while (q.isNotEmpty()) q.removeFirst().run() }
}

class HistogramEngineTest {
    private val d = QueueDispatcher()
    private var results = 0
    private val engine = HistogramEngine(CoroutineScope(SupervisorJob() + d), d) { results++ }.also { d.runAll() } // start the worker

    private fun submit(serial: Long, raw: IntArray = intArrayOf(2000, 2010, 2049), span: Pair<Int, Int> = 2000 to 2049, gain: GainMode = GainMode.HIGH, denoise: Int = 1) =
        engine.submit(raw, "c", gain, serial, denoise, raw.min(), raw.max(), span.first, span.second)

    @Test fun inactivePanelCostsNothing() {
        submit(1); d.runAll()
        assertEquals(0, engine.cache.computations); assertEquals(0, results)
    }

    @Test fun binningHappensOnTheWorkerNotTheCaller() {
        engine.active = true
        submit(1)
        assertEquals(0, engine.cache.computations) // nothing ran inline on the submitting (UI) thread
        d.runAll()
        assertEquals(1, engine.cache.computations); assertEquals(1, results); assertEquals(1L, engine.result.serial)
    }

    @Test fun underLoadStaleFramesAreSkippedAndOnlyTheNewestIsBinned() {
        engine.active = true
        for (s in 1L..10L) submit(s) // ten frames arrive while the worker is busy / not scheduled
        d.runAll()
        // The first frame went straight to the idle worker; frames 2..9 were conflated away; the newest one is what ends up published.
        assertEquals(2, engine.cache.computations); assertEquals(10L, engine.result.serial)
    }

    @Test fun repeatSubmissionsDoNoWork() {
        engine.active = true
        submit(1); d.runAll()
        submit(1); submit(1)
        assertEquals(0, d.pending) // not even queued
        assertEquals(1, engine.cache.computations)
        submit(2); d.runAll(); assertEquals(2, engine.cache.computations)
    }

    @Test fun gainDenoiseAndSpanChangesRebin() {
        engine.active = true
        submit(1); d.runAll()
        submit(1, gain = GainMode.LOW); d.runAll(); assertEquals(2, engine.cache.computations)
        submit(1, gain = GainMode.LOW, denoise = 4); d.runAll(); assertEquals(3, engine.cache.computations)
        submit(1, gain = GainMode.LOW, denoise = 4, span = 1900 to 2049); d.runAll(); assertEquals(4, engine.cache.computations) // widened domain
        assertEquals(1900, engine.result.lo)
    }

    @Test fun binCountIsClamped() { engine.bins = 5; assertEquals(64, engine.bins); engine.bins = 500; assertEquals(128, engine.bins) }

    @Test fun resetDropsTheResultSoACameraSwapRecomputes() {
        engine.active = true
        submit(1); d.runAll(); engine.reset()
        assertTrue(engine.result.isEmpty)
        submit(1); d.runAll(); assertEquals(2, engine.cache.computations)
    }

    @Test fun statsCountOfferedRepeatsComputedAndLag() {
        engine.active = true
        submit(1); d.runAll(); submit(1); submit(1)           // two exact repeats: counted, never queued
        for (s in 2L..5L) submit(s)                            // four new frames arrive while the worker is not scheduled
        var st = engine.stats()
        assertEquals(5, st.submitted); assertEquals(2, st.repeats); assertEquals(1, st.computed); assertEquals(4L, st.lagFrames)
        d.runAll(); st = engine.stats()
        assertEquals(0L, st.lagFrames); assertEquals(0, st.errors)
        assertTrue(st.computed < st.submitted) // stale frames were conflated, not all binned
    }

    @Test fun aThrowingBinPassIsReportedAndTheWorkerKeepsRunning() {
        val dd = QueueDispatcher(); var reported: Throwable? = null; var published = 0; var failNext = true
        val cache = object : com.openir.core.HistogramCache() {
            override fun update(raw: IntArray, cameraId: String, gain: GainMode, serial: Long, denoiseFrames: Int, bins: Int, lo: Int, hi: Int): com.openir.core.HistogramBuffer {
                if (failNext) { failNext = false; throw IllegalStateException("boom") }
                return super.update(raw, cameraId, gain, serial, denoiseFrames, bins, lo, hi)
            }
        }
        val e = HistogramEngine(CoroutineScope(SupervisorJob() + dd), dd, cache, { reported = it }) { published++ }.also { dd.runAll() }
        e.active = true
        val raw = intArrayOf(2000, 2010, 2049)
        e.submit(raw, "c", GainMode.HIGH, 1, 1, 2000, 2049, 2000, 2049); dd.runAll()
        assertTrue(reported is IllegalStateException); assertEquals(1, e.stats().errors); assertEquals(0, published)
        e.submit(raw, "c", GainMode.HIGH, 2, 1, 2000, 2049, 2000, 2049); dd.runAll()
        assertEquals(1, published); assertEquals(1, e.cache.computations) // the worker survived and published the next frame
    }
}
