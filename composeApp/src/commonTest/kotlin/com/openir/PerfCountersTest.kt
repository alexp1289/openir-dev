package com.openir

import com.openir.core.CalibrationLookupStats
import com.openir.core.CsvQueueStats
import com.openir.core.DurationWindow
import com.openir.core.LabelCacheStats
import com.openir.core.LutStats
import com.openir.core.MeasurementEpoch
import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiResult
import com.openir.core.RoiStats
import com.openir.core.RoiStatsCache
import com.openir.core.RoiStatsStore
import com.openir.core.RawCelsiusLut
import com.openir.diag.FeatureDiagnostics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PerfCountersTest {
    @Test fun durationWindowReportsAverageP95AndMax() {
        val w = DurationWindow(100)
        assertEquals(0L, w.summary().total)
        for (i in 1..100) w.record(i * 1_000_000L) // 1..100 ms
        val s = w.summary()
        assertEquals(100, s.window); assertEquals(100L, s.total)
        assertEquals(50.5, s.avgMs, 1e-9); assertEquals(95.0, s.p95Ms, 1e-9); assertEquals(100.0, s.maxMs, 1e-9)
    }

    @Test fun durationWindowKeepsOnlyTheLatestSamples() {
        val w = DurationWindow(10)
        repeat(10) { w.record(1_000_000_000L) } // ten slow ones
        repeat(10) { w.record(1_000_000L) }     // then ten fast ones replace them
        val s = w.summary()
        assertEquals(20L, s.total); assertEquals(10, s.window)
        assertEquals(1.0, s.maxMs, 1e-9, "old slow samples have rolled out of the window")
    }

    @Test fun lutStatsTrackGenerationAndBuildTime() {
        val s = LutStats()
        assertEquals(0L, s.generation)
        s.noteBuild(3.0); s.noteHit(); s.noteHit(); s.noteBuild(1.0)
        assertEquals(2L, s.generation); assertEquals(2L, s.builds); assertEquals(2L, s.hits)
        assertEquals(1.0, s.lastBuildMs); assertEquals(3.0, s.maxBuildMs)
    }

    @Test fun calibrationDefaultMissesAreCountedSeparatelyFromStoreReads() {
        val s = CalibrationLookupStats()
        s.noteStoreRead(foundNothing = true); s.noteStoreRead(foundNothing = false); s.noteMemo(); s.noteOverride()
        assertEquals(2L, s.storeReads); assertEquals(1L, s.defaultMisses); assertEquals(1L, s.memoHits); assertEquals(1L, s.overrideHits)
    }

    @Test fun labelStatsCountMeasurementsAsReusePlusBuilds() {
        val s = LabelCacheStats(); s.noteBuild(); s.noteReuse(); s.noteReuse()
        assertEquals(3L, s.measures)
    }

    @Test fun csvQueueDepthPeakAndBackpressure() {
        val s = CsvQueueStats()
        assertTrue(s.tryEnqueue(2)); assertTrue(s.tryEnqueue(2))
        assertEquals(2L, s.depth); assertEquals(2L, s.peakDepth)
        assertFalse(s.tryEnqueue(2), "full: the third row is refused"); assertEquals(1L, s.dropped); assertEquals(2L, s.enqueued)
        s.noteWrite(10, ok = true); assertEquals(1L, s.depth)
        assertTrue(s.tryEnqueue(2)); assertEquals(2L, s.peakDepth, "the peak never exceeds the limit")
        s.noteWrite(10, ok = false); assertEquals(20L, s.bytes); assertEquals(1L, s.failures)
    }

    @Test fun roiCacheCountsScansHitsAndTimesOnlyRealScans() {
        val c = RoiStatsCache(); val raw = IntArray(16 * 12) { 100 + it }
        val box = RoiBox(NormPoint(0f, 0f), NormPoint(1f, 1f)); val lut = RawCelsiusLut.build(0, 1000) { it / 10.0 }
        val a = c.measure(raw, 16, 12, box, "k", lut, 1L)
        val b = c.measure(raw, 16, 12, box, "k", lut, 1L)
        assertSame(a, b); assertEquals(1, c.scans); assertEquals(1L, c.hits)
        assertEquals(1L, c.scanTimes.summary().total, "a memo hit is not a timed scan")
        c.measure(raw, 16, 12, box, "k", lut, 2L) // a new epoch must rescan
        assertEquals(2, c.scans); assertEquals(2L, c.scanTimes.summary().total)
    }

    @Test fun storeDropsStaleAndWrongGenerationResults() {
        val store = RoiStatsStore(); val st = RoiStats(1.0, 2.0, 1.5, 4)
        fun r(epoch: Long, serial: Long, version: Int = 1) = RoiResult(7, epoch, serial, 16, 12, version, st)
        val first = r(1, 10)
        assertSame(first, store.accept(null, first, 1, 16, 12, 1))
        val older = r(1, 9)
        assertSame(first, store.accept(first, older, 1, 16, 12, 1)); assertEquals(1L, store.staleDropped)
        val oldEpoch = r(1, 11)
        assertSame(first, store.accept(first, oldEpoch, 2, 16, 12, 1), "computed before a camera swap or rotation"); assertEquals(2L, store.staleDropped)
        val moved = r(1, 12, version = 1)
        assertSame(first, store.accept(first, moved, 1, 16, 12, 2), "the shape was dragged since"); assertEquals(3L, store.staleDropped)
        val newer = r(1, 12)
        assertSame(newer, store.accept(first, newer, 1, 16, 12, 1)); assertEquals(3L, store.staleDropped)
        MeasurementEpoch().bump()
    }

    @Test fun summaryLinesCarryCountsAndNoTemperatureValues() {
        val lut = LutStats().apply { noteBuild(2.5); noteHit() }
        val cal = CalibrationLookupStats().apply { noteStoreRead(true); noteMemo() }
        val line = FeatureDiagnostics.lutSummaryText(lut, cal)
        assertTrue("generation 1" in line && "rebuilds 1" in line && "nothing saved 1" in line, line)
        val roi = FeatureDiagnostics.roiSummaryText(3, 2, 1, 0, RoiStatsCache(), 0)
        assertTrue("active shapes 3 (spots 2, box 1, line 0)" in roi && "late results dropped 0 (scans run inline" in roi, roi)
        val csv = FeatureDiagnostics.csvSummaryText(CsvQueueStats())
        assertTrue("dropped for a stalled drive 0" in csv && "file closed" !in csv, csv)
        val labels = FeatureDiagnostics.labelSummaryText(LabelCacheStats().apply { noteBuild(); noteReuse() })
        assertTrue("2 measured" in labels && "reused 1, rebuilt 1" in labels, labels)
    }
}
