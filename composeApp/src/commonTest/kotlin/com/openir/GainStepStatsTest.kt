package com.openir

import com.openir.diag.FrameAggregate
import com.openir.diag.GainStepResult
import com.openir.diag.GainStepStats
import com.openir.diag.RepeatedFrameDetector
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
        // 25 Hz for 90 s: 20 C for the first 84 s, 22 C for the last 6 s
        var t = 0L; var serial = 0L
        while (t < 90_000) { assertFalse(s.add(t, serial++, "HIGH", if (t < 84_000) agg(1000, 20f) else agg(1100, 22f))); t += 40 }
        assertTrue(s.add(90_000, serial, "HIGH", agg(1100, 22f))) // first frame past 90 s asks for completion
        val line = assertNotNull(s.finish(90_000))
        assertTrue("Gain step #1 High Gain complete (90.0 s) [Subject #1]" in line, line)
        assertTrue("frames=2250" in line, line)
        assertTrue("C[min=19.00 mean=" in line && "max=23.00]" in line, line)
        assertTrue("settled(last 5.0 s" in line && "C mean=22.00" in line, line)
        assertTrue("aggregates only" in line)
        assertNull(s.finish(90_000)) // logged once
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
        var t = 0L; while (t < 90_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        val line = assertNotNull(s.finish(90_000))
        assertTrue("samples=OK(2250 of ~2250 expected)" in line, line)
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
        val line = assertNotNull(s.finish(90_000))
        assertTrue("no frames at this gain" in line && "INCOMPLETE(0 of ~2250 expected)" in line, line)
    }

    /** The Subject END tally counts log lines by prefix; the step summary must never be mistaken for any of those events. */
    @Test fun summaryLineDoesNotCollideWithSubjectTallyPrefixes() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25); s.add(0, 1, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(90_000))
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
        var t = 0L; while (t < 90_000) { s.add(t, t, "HIGH", agg(1000, if (t < 6_000) 19f else if (t >= 84_000) 21f else 20f)); t += 40 }
        val line = assertNotNull(s.finish(90_000))
        // the 19 C re-settling in the first 6 s is skipped: baseline is the 6-11 s window (20 C), so drift is +1.0 not +2.0
        assertTrue("drift(settled-vs 6.0-11.0 s)=+1.000 C" in line, line)
        assertTrue("frameMeanSD=" in line, line)
    }
    @Test fun postSwitchSettlingIsNotCountedAsDrift() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        var t = 0L; while (t < 90_000) { s.add(t, t, "HIGH", agg(1000, if (t < 6_000) 15f else 20f)); t += 40 } // settles after 6 s, then perfectly flat
        assertTrue("drift(settled-vs 6.0-11.0 s)=+0.000 C" in assertNotNull(s.finish(90_000)))
    }
    @Test fun stepShorterThanTheSkipHasNoDriftFigure() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1)
        var t = 0L; while (t < 5_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        assertFalse("drift(" in assertNotNull(s.finish(5_000)))
    }
    @Test fun repeatedFramesAreCountedAsNucNotMeasured() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        s.add(0, 1, "HIGH", agg(1000, 20f)); s.add(40, 2, "HIGH", agg(9000, 99f), repeatedFrame = true); s.add(80, 3, "HIGH", agg(9000, 99f), repeatedFrame = true); s.add(120, 4, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(1_000))
        assertTrue("frames=2 " in line && "nucFrames=2" in line && "max=21.00]" in line, line)
    }
    @Test fun repeatedFrameAtOtherGainStaysOtherGain() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1)
        s.add(0, 1, "LOW", agg(5000, 90f), repeatedFrame = true); s.add(40, 2, "HIGH", agg(1000, 20f))
        assertTrue("frames=1 otherGainFrames=1 nucFrames=0" in assertNotNull(s.finish(1_000)))
    }
    @Test fun detectorFlagsOnlyFramesIdenticalToThePreviousOne() {
        val d = RepeatedFrameDetector()
        val a = FrameAggregate.of(intArrayOf(1, 2, 3, 4), floatArrayOf(1f, 2f, 3f, 4f))!!
        val same = FrameAggregate.of(intArrayOf(1, 2, 3, 4), floatArrayOf(1f, 2f, 3f, 4f))!!
        val swapped = FrameAggregate.of(intArrayOf(4, 3, 2, 1), floatArrayOf(4f, 3f, 2f, 1f))!! // same min/max/mean, different content
        val other = FrameAggregate.of(intArrayOf(1, 2, 3, 5), floatArrayOf(1f, 2f, 3f, 5f))!!
        assertFalse(d.isRepeat(a)); assertTrue(d.isRepeat(same)); assertTrue(d.isRepeat(same))
        assertFalse(d.isRepeat(swapped)); assertFalse(d.isRepeat(other))
        d.reset(); assertFalse(d.isRepeat(other))
    }
    @Test fun trajectoryShowsOneMeanPerTenSecondWindowAndGaps() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1)
        var t = 0L
        while (t < 30_000) { if (t !in 10_000L until 20_000L) s.add(t, t, "HIGH", agg(1000, 20f + (t / 10_000).toFloat())); t += 40 } // window 1 has no frames
        val line = assertNotNull(s.finish(30_000))
        assertTrue("trajectory(10.0 s windows, C)=[20.00, -, 22.00]" in line, line)
    }
    @Test fun fullStepTrajectoryHasNineWindows() {
        val s = step(); var t = 0L
        while (t < 90_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        val line = assertNotNull(s.finish(90_000))
        assertEquals(9, "trajectory(".let { line.substringAfter(it).substringAfter("=[").substringBefore("]").split(", ").size }, line)
    }
    @Test fun shutterJumpIsPostFrameMinusPreMean() {
        val s = GainStepStats(1, "High Gain", "HIGH", 0, 1, fps = 25)
        var t = 0L
        while (t < 10_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        repeat(18) { s.add(t, t, "HIGH", agg(1000, 20f), repeatedFrame = true); t += 40 } // shutter hold
        while (t < 20_000) { s.add(t, t, "HIGH", agg(1010, 20.5f)); t += 40 }               // reading steps after the shutter
        val line = assertNotNull(s.finish(20_000))
        assertTrue("shutterJumps(1)=[@10.0s held=18 dC=+0.50 dRaw=+10.0]" in line, line)
    }
    @Test fun noJumpWhenReadingIsUnchangedAcrossShutterIsStillReportedAsZero() {
        val s = step(); var t = 0L
        while (t < 5_000) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
        repeat(10) { s.add(t, t, "HIGH", agg(1000, 20f), nucActive = true); t += 40 }
        s.add(t, t, "HIGH", agg(1000, 20f))
        assertTrue("dC=+0.00" in assertNotNull(s.finish(6_000)))
    }
    @Test fun shortBlipsAndEventsWithoutAPreMeanAreNotJumps() {
        val s = step()
        repeat(10) { s.add(it * 40L, it.toLong(), "HIGH", agg(1000, 20f), repeatedFrame = true) } // hold before any genuine frame: no pre-mean
        var t = 400L; s.add(t, 99, "HIGH", agg(1000, 20f))
        repeat(2) { t += 40; s.add(t, 100, "HIGH", agg(1000, 20f), repeatedFrame = true) }        // only 2 held frames
        t += 40; s.add(t, 101, "HIGH", agg(1100, 25f))
        val line = assertNotNull(s.finish(2_000))
        assertTrue("shutterJumps=none" in line, line)
    }
    @Test fun jumpListIsCappedButCounted() {
        val s = step(); var t = 0L
        repeat(8) {
            repeat(30) { s.add(t, t, "HIGH", agg(1000, 20f)); t += 40 }
            repeat(5) { s.add(t, t, "HIGH", agg(1000, 20f), repeatedFrame = true); t += 40 }
        }
        s.add(t, t, "HIGH", agg(1000, 20f))
        val line = assertNotNull(s.finish(t + 40))
        assertTrue("shutterJumps(8)=[" in line && "; +2 more]" in line, line)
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
