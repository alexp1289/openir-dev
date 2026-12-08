package com.openir

import com.openir.diag.FrameAggregate
import com.openir.diag.GainStepResult
import com.openir.diag.GainStepStats
import com.openir.diag.gainComparisonLine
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
        // 25 Hz for 120 s: 20 C for the first 114 s, 22 C for the last 6 s
        var t = 0L; var serial = 0L
        while (t < 120_000) { assertFalse(s.add(t, serial++, "HIGH", if (t < 114_000) agg(1000, 20f) else agg(1100, 22f))); t += 40 }
        assertTrue(s.add(120_000, serial, "HIGH", agg(1100, 22f))) // first frame past 120 s asks for completion
        val line = assertNotNull(s.finish(120_000))
        assertTrue("Gain step #1 High Gain complete (120.0 s) [Subject #1]" in line, line)
        assertTrue("frames=3000" in line, line)
        assertTrue("C[min=19.00 mean=" in line && "max=23.00]" in line, line)
        assertTrue("settled(last 5.0 s" in line && "C mean=22.00" in line, line)
        assertTrue("aggregates only" in line)
        assertNull(s.finish(120_000)) // logged once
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
        var t = 0L; while (t < 120_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        val line = assertNotNull(s.finish(120_000))
        assertTrue("samples=OK(3000 of ~3000 expected)" in line, line)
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
        val line = assertNotNull(s.finish(120_000))
        assertTrue("no frames at this gain" in line && "INCOMPLETE(0 of ~3000 expected)" in line, line)
    }

    /** The Subject END tally counts log lines by prefix; the step summary must never be mistaken for any of those events. */
    @Test fun summaryLineDoesNotCollideWithSubjectTallyPrefixes() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25); s.add(0, 1, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(120_000))
        listOf("Frame-counter stall", "Gain command:", "Gain transition", "NUC hold started", "Reading outside").forEach { assertFalse(line.startsWith(it), it) }
    }

    @Test fun nucFramesAreCountedButNotMeasured() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        s.add(0, 1, "HIGH", agg(1000, 20f)); s.add(40, 2, "HIGH", agg(9000, 99f), nucActive = true); s.add(80, 3, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(1_000))
        assertTrue("frames=2" in line && "nucFrames=1" in line && "max=21.00]" in line, line)
    }
    @Test fun driftAndFrameNoiseAreReported() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        var t = 0L; while (t < 120_000) { s.add(t, t, "HIGH", agg(1000, if (t < 5_000) 20f else if (t >= 114_000) 21f else 20.5f)); t += 40 }
        val line = assertNotNull(s.finish(120_000))
        assertTrue("drift(settled-first 5.0 s)=+1.000 C" in line, line)
        assertTrue("frameMeanSD=" in line, line)
    }
    @Test fun comparisonLineShowsDeltasVsFirstStepAndFlagsIncomplete() {
        val r = listOf(
            GainStepResult(1, "High Gain", true, true, 22.10, 1.0),
            GainStepResult(2, "Low Gain", true, true, 22.45, 1.0),
            GainStepResult(3, "High Gain", false, true, 22.12, 1.0),
        )
        val line = assertNotNull(gainComparisonLine(1, r))
        assertTrue("#2 Low Gain +0.35 C" in line && "#3 High Gain +0.02 C" in line, line)
        assertTrue("#3 High Gain 22.12 C*" in line && "* = ended early" in line, line)
        assertTrue(line.startsWith("Gain comparison [Subject #1]"))
    }
    @Test fun comparisonNeedsTwoMeasuredSteps() {
        assertNull(gainComparisonLine(1, listOf(GainStepResult(1, "High Gain", true, true, 20.0, 1.0))))
        assertNull(gainComparisonLine(1, listOf(GainStepResult(1, "High Gain", true, true, null, null), GainStepResult(2, "Low Gain", true, true, 20.0, 1.0))))
    }

    @Test fun fourStepComparisonListsAllStepsWithDeltasVsStepOneAndMarkers() {
        val r = listOf(
            GainStepResult(1, "High Gain", true, true, 30.00, 1.0),
            GainStepResult(2, "Low Gain", true, true, 30.40, 1.0),
            GainStepResult(3, "High Gain", true, true, 30.05, 1.0),
            GainStepResult(4, "Low Gain", false, true, 30.38, 1.0),
        )
        val line = assertNotNull(gainComparisonLine(2, r))
        assertTrue("#1 High Gain 30.00 C | #2 Low Gain 30.40 C | #3 High Gain 30.05 C | #4 Low Gain 30.38 C*" in line, line)
        assertTrue("vs step #1: #2 Low Gain +0.40 C, #3 High Gain +0.05 C, #4 Low Gain +0.38 C" in line, line)
        assertTrue("* = ended early or incomplete samples" in line)
    }
}
