package com.openir

import com.openir.diag.FrameAggregate
import com.openir.diag.GainStepStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GainStepStatsTest {
    private fun agg(raw: Int, c: Float) = FrameAggregate.of(intArrayOf(raw - 10, raw, raw + 10), floatArrayOf(c - 1f, c, c + 1f))!!
    private fun step(start: Long = 0) = GainStepStats(1, "High Gain", "HIGH", start, 1)

    @Test fun aggregateOfFrameHasMinMeanMax() {
        val a = agg(1000, 25f)
        assertEquals(990, a.rawMin); assertEquals(1010, a.rawMax); assertEquals(1000.0, a.rawMean)
        assertEquals(24f, a.cMin); assertEquals(26f, a.cMax); assertEquals(25.0, a.cMean, 1e-6)
    }
    @Test fun mismatchedSizesAreRejected() { assertNull(FrameAggregate.of(intArrayOf(1, 2), floatArrayOf(1f))) }

    @Test fun completeStepSummarisesWholeStepAndSettledTail() {
        val s = step()
        // 25 Hz for 30 s: 20 C for the first 24 s, 22 C for the last 6 s
        var t = 0L; var serial = 0L
        while (t < 30_000) { assertFalse(s.add(t, serial++, "HIGH", if (t < 24_000) agg(1000, 20f) else agg(1100, 22f))); t += 40 }
        assertTrue(s.add(30_000, serial, "HIGH", agg(1100, 22f))) // first frame past 30 s asks for completion
        val line = assertNotNull(s.finish(30_000))
        assertTrue("Gain step #1 High Gain complete (30.0 s) [Subject #1]" in line, line)
        assertTrue("frames=750" in line, line)
        assertTrue("C[min=19.00 mean=" in line && "max=23.00]" in line, line)
        assertTrue("settled(last 5.0 s" in line && "C mean=22.00" in line, line)
        assertTrue("aggregates only" in line)
        assertNull(s.finish(30_000)) // logged once
    }
    @Test fun earlySwitchIsReportedAsEarlyAndFramesAtOtherGainAreExcluded() {
        val s = step()
        s.add(0, 1, "LOW", agg(5000, 90f)); s.add(40, 2, "HIGH", agg(1000, 20f)); s.add(80, 3, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(12_340))
        assertTrue("ended early after 12.3 s" in line, line)
        assertTrue("frames=2 otherGainFrames=1" in line, line)
        assertTrue("C mean=20.00" in line, line)
        assertEquals(3L, s.lastSerial)
    }
    @Test fun stepWithNoMatchingFramesSaysSo() {
        val s = step(); s.add(0, 1, "LOW", agg(5000, 90f))
        assertTrue("no frames at this gain" in assertNotNull(s.finish(1_000)))
    }
    @Test fun negativeTemperaturesFormatWithSign() {
        val s = step(); s.add(0, 1, "HIGH", agg(500, -5.5f))
        assertTrue("mean=-5.50" in assertNotNull(s.finish(1_000)))
    }

    @Test fun completeStepAtNativeRateIsMarkedOk() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        var t = 0L; while (t < 30_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        val line = assertNotNull(s.finish(30_000))
        assertTrue("samples=OK(750 of ~750 expected)" in line, line)
    }
    @Test fun stallsMakeTheStepIncompleteAndEarlyEndIsFlagged() {
        val s = GainStepStats(2, "Low Gain", "LOW", 0, 1, fps = 25)
        var t = 0L; while (t < 10_000) { s.add(t, t, "LOW", agg(2000, 80f)); t += 200 } // 5 Hz instead of 25 Hz
        val line = assertNotNull(s.finish(20_000))
        assertTrue("ended early after 20.0 s" in line, line)
        assertTrue("samples=INCOMPLETE(50 of ~500 expected)" in line, line)
    }
    @Test fun noFramesAtAllIsStillReportedIncomplete() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        val line = assertNotNull(s.finish(30_000))
        assertTrue("no frames at this gain" in line && "INCOMPLETE(0 of ~750 expected)" in line, line)
    }

    /** The Subject END tally counts log lines by prefix; the step summary must never be mistaken for any of those events. */
    @Test fun summaryLineDoesNotCollideWithSubjectTallyPrefixes() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25); s.add(0, 1, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(30_000))
        listOf("Frame-counter stall", "Gain command:", "Gain transition", "NUC hold started", "Reading outside").forEach { assertFalse(line.startsWith(it), it) }
    }
}
