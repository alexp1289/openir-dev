package com.openir

import com.openir.core.Calibration
import com.openir.core.Environment
import com.openir.core.MeasurementEpoch
import com.openir.core.NormPoint
import com.openir.core.RawCelsiusLut
import com.openir.core.Radiometry
import com.openir.core.RoiBox
import com.openir.core.RoiResult
import com.openir.core.RoiStats
import com.openir.core.RoiStatsCache
import com.openir.core.RoiStatsStore
import com.openir.device.GainMode
import com.openir.settings.AppSettings
import com.russhwolf.settings.MapSettings
import com.russhwolf.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RoiPerfPrepTest {
    // A pure, non-trivial conversion standing in for factory + user calibration + environment compensation.
    private fun direct(raw: Int): Double = Radiometry(Calibration(1.02, -0.4), Environment(0.6, 25.0, 2.0, 40.0)).let { r ->
        r.calibration.apply(r.environment.compensate(raw / 64.0 - 273.15))
    }
    private val w = 16; private val h = 12
    private val raw = IntArray(w * h) { 19_000 + (it * 37) % 900 }
    private val full = RoiBox(NormPoint(0f, 0f), NormPoint(1f, 1f))

    // ---- raw -> Celsius table ----
    @Test fun tableReturnsExactlyTheDirectConversionForEveryCount() {
        val lut = RawCelsiusLut.build(0, 30_000, ::direct)
        for (r in 0..30_000) assertEquals(direct(r), lut.celsius(r), "count $r")
        assertEquals(30_001, lut.size)
    }

    @Test fun countsOutsideTheTableFallBackToTheDirectConversion() {
        val lut = RawCelsiusLut.build(10_000, 20_000, ::direct)
        for (r in listOf(-5, 0, 9_999, 20_001, 65_535)) assertEquals(direct(r), lut.celsius(r), "count $r")
    }

    @Test fun defaultTableCoversTheWhole16BitDomain() {
        val lut = RawCelsiusLut.build(direct = ::direct)
        assertEquals(RawCelsiusLut.MAX_RAW + 1, lut.size)
        assertEquals(direct(65_535), lut.celsius(65_535))
    }

    @Test fun scanThroughTheTableMatchesTheDirectScanExactly() {
        val lut = RawCelsiusLut.build(direct = ::direct)
        for (box in listOf(full, RoiBox(NormPoint(0.2f, 0.1f), NormPoint(0.7f, 0.9f)), RoiBox(NormPoint(0.5f, 0.5f), NormPoint(0.5f, 0.5f)))) {
            val a = RoiStats.measure(raw, w, h, box, ::direct); val b = RoiStats.measure(raw, w, h, box, lut)
            assertEquals(a.minC, b.minC); assertEquals(a.maxC, b.maxC); assertEquals(a.avgC, b.avgC); assertEquals(a.pixels, b.pixels)
        }
    }

    // ---- per-shape cache + generation key ----
    @Test fun eachShapeKeepsItsOwnMemoSoSeveralBoxesNeverEvictEachOther() {
        val lut = RawCelsiusLut.build(direct = ::direct)
        val store = RoiStatsStore()
        val boxA = full; val boxB = RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f))
        repeat(5) { store.forShape(1).measure(raw, w, h, boxA, "k", lut); store.forShape(2).measure(raw, w, h, boxB, "k", lut) }
        assertEquals(2, store.shapes); assertEquals(2, store.scans, "one scan per shape, then cache hits")
        store.remove(2); assertEquals(1, store.shapes)
        store.clear(); assertEquals(0, store.shapes)
    }

    @Test fun aSingleSharedMemoWouldThrashWithTwoShapes() { // documents why the store exists
        val lut = RawCelsiusLut.build(direct = ::direct)
        val one = RoiStatsCache()
        val boxB = RoiBox(NormPoint(0f, 0f), NormPoint(0.5f, 0.5f))
        repeat(3) { one.measure(raw, w, h, full, "k", lut); one.measure(raw, w, h, boxB, "k", lut) }
        assertEquals(6, one.scans)
    }

    @Test fun aNewEpochForcesARescanEvenOnTheSameFrameAndBounds() {
        val lut = RawCelsiusLut.build(direct = ::direct)
        val c = RoiStatsCache()
        val a = c.measure(raw, w, h, full, "k", lut, epoch = 1)
        assertSame(a, c.measure(raw, w, h, full, "k", lut, epoch = 1)); assertEquals(1, c.scans)
        c.measure(raw, w, h, full, "k", lut, epoch = 2); assertEquals(2, c.scans)
    }

    @Test fun tableAndLambdaPathsReturnTheSameNumbersThroughTheCache() {
        val lut = RawCelsiusLut.build(direct = ::direct)
        val a = RoiStatsCache().measure(raw, w, h, full, "k", ::direct)
        val b = RoiStatsCache().measure(raw, w, h, full, "k", lut)
        assertEquals(a.minC, b.minC); assertEquals(a.maxC, b.maxC); assertEquals(a.avgC, b.avgC)
    }

    @Test fun epochCountsUp() { val e = MeasurementEpoch(); assertEquals(0L, e.value); e.bump(); e.bump(); assertEquals(2L, e.value) }

    private fun result(epoch: Long, serial: Long, shape: Int = 1, version: Int = 0, width: Int = w, height: Int = h) =
        RoiResult(shape, epoch, serial, width, height, version, RoiStats.measure(raw, w, h, full, ::direct))

    @Test fun aResultIsOnlyCurrentForTheSameEpochSensorGridAndShapeVersion() {
        val r = result(epoch = 3, serial = 10, version = 7)
        assertTrue(r.isCurrent(3, w, h, 7))
        assertFalse(r.isCurrent(4, w, h, 7), "camera swap / rotation / playback happened")
        assertFalse(r.isCurrent(3, h, w, 7), "rotated by 90 degrees")
        assertFalse(r.isCurrent(3, w, h, 8), "the shape was dragged or resized")
    }

    @Test fun serialsOrderResultsOnlyWithinOneEpoch() {
        val shown = result(epoch = 1, serial = 500)
        assertTrue(result(epoch = 1, serial = 501).supersedes(shown))
        assertFalse(result(epoch = 1, serial = 499).supersedes(shown), "an older result that finishes late is dropped")
        assertFalse(result(epoch = 1, serial = 500).supersedes(shown))
        assertTrue(result(epoch = 2, serial = 3).supersedes(shown), "serials restart after a camera swap, so a newer epoch always wins")
        assertFalse(result(epoch = 0, serial = 900).supersedes(shown), "a result from before the swap never replaces one from after")
        assertTrue(result(epoch = 1, serial = 1, shape = 2).supersedes(shown), "different shapes do not compete")
        assertTrue(result(epoch = 1, serial = 1).supersedes(null))
    }

    // ---- calibration store read is remembered ----
    private class CountingSettings(private val d: MapSettings = MapSettings()) : Settings by d {
        var reads = 0
        override fun getStringOrNull(key: String): String? { reads++; return d.getStringOrNull(key) }
    }

    @Test fun uncalibratedCameraReadsTheStoreOnlyOnce() {
        val store = CountingSettings(); val s = AppSettings(store)
        val before = store.reads
        repeat(1_000) { assertTrue(s.calibration("cam", GainMode.HIGH).isDefault) }
        assertEquals(1, store.reads - before, "the 'nothing saved' answer is remembered")
    }

    @Test fun savingOrImportingCalibrationInvalidatesTheRememberedValue() {
        val store = CountingSettings(); val s = AppSettings(store)
        assertTrue(s.calibration("cam", GainMode.HIGH).isDefault)
        s.setCalibration("cam", GainMode.HIGH, Calibration(1.1, 0.5))
        assertEquals(1.1, s.calibration("cam", GainMode.HIGH).slope)
        s.setCalibration("cam", GainMode.HIGH, Calibration())
        assertTrue(s.calibration("cam", GainMode.HIGH).isDefault)
        assertTrue(s.calibration("other", GainMode.LOW).isDefault) // remembered as default...
        s.importJson("""{"format":"openir-settings","version":1,"settings":{"cal.other.LOW":"1.25|-0.3"}}""")
        assertEquals(1.25, s.calibration("other", GainMode.LOW).slope, "...until a profile import changes it")
        assertEquals(-0.3, s.calibration("other", GainMode.LOW).offsetC)
    }
}
