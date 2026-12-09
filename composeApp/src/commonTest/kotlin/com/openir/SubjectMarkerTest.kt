package com.openir

import com.openir.diag.LogMeta
import com.openir.diag.OpenIrLogger
import com.openir.diag.SubjectMarker
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubjectMarkerTest {
    private var now = 1_000_000L
    @BeforeTest fun reset() { OpenIrLogger.resetForTest(); now = 1_000_000L; OpenIrLogger.clock = { now } }
    private fun marker() = SubjectMarker({ now })
    private fun lines() = OpenIrLogger.snapshot().filter { it.tag == "Subject" }

    @Test fun startThenEndLogsNumberedBracketsWithSerialGainAndElapsed() {
        val m = marker()
        assertTrue(m.tap(10, "HIGH")); now += 5_000
        assertTrue(m.tap(135, "LOW"))
        val l = lines()
        assertEquals(2, l.size)
        assertTrue(l[0].message.startsWith("Subject #1 START at "), l[0].message)
        assertEquals("10", l[0].meta[LogMeta.FRAME_SERIAL]); assertEquals("HIGH", l[0].meta[LogMeta.GAIN_MODE])
        assertTrue(l[1].message.startsWith("Subject #1 END elapsed=5000 ms autoClosed=false"), l[1].message)
        assertEquals("135", l[1].meta[LogMeta.FRAME_SERIAL]); assertEquals("LOW", l[1].meta[LogMeta.GAIN_MODE])
        assertFalse(m.active)
        now += 1_000; m.tap(200, "LOW")
        assertTrue(lines().last().message.startsWith("Subject #2 START"))
    }

    @Test fun doubleTapsWithin400msAreIgnored() {
        val m = marker()
        assertTrue(m.tap(1, "HIGH")); now += 399
        assertFalse(m.tap(2, "HIGH"), "debounced")
        assertTrue(m.active); assertEquals(1, lines().size)
        now += 1
        assertTrue(m.tap(3, "HIGH")); assertFalse(m.active)
    }

    @Test fun startingWhileOpenAutoClosesThePreviousSubject() {
        val m = marker()
        m.start(1, "HIGH"); now += 2_000
        m.start(80, "LOW")
        val msgs = lines().map { it.message }
        assertEquals(3, msgs.size)
        assertTrue(msgs[1].startsWith("Subject #1 END elapsed=2000 ms autoClosed=true"), msgs[1])
        assertTrue(msgs[2].startsWith("Subject #2 START"))
        assertTrue(m.active); assertEquals(2, m.number)
    }

    @Test fun closeAtCaptureEndAutoClosesAndResetRestartsNumbering() {
        val m = marker(); m.start(1, null); now += 700
        m.close(9, "HIGH")
        assertTrue(lines().last().message.contains("autoClosed=true")); assertFalse(m.active)
        m.close(9, "HIGH"); assertEquals(2, lines().size, "nothing open: no-op")
        m.reset(); now += 1000; m.tap(1, "HIGH")
        assertTrue(lines().last().message.startsWith("Subject #1 START"))
    }

    @Test fun isDebouncedMatchesWhatTapWouldIgnore() {
        val m = marker()
        assertFalse(m.isDebounced(), "first tap is never debounced")
        m.tap(1, "HIGH"); now += 399
        assertTrue(m.isDebounced()); assertFalse(m.tap(2, "HIGH"))
        now += 1
        assertFalse(m.isDebounced()); assertTrue(m.tap(3, "HIGH"))
        m.reset(); assertFalse(m.isDebounced())
    }

    @Test fun completedSequenceEndsTheSubjectWithoutAutoClose() {
        val m = marker(); m.start(1, "HIGH"); now += 360_000
        m.close(9, "LOW", autoClosed = false, scene = "sequence=complete steps=4/4")
        val end = lines().last().message
        assertTrue(end.startsWith("Subject #1 END elapsed=360000 ms autoClosed=false sequence=complete steps=4/4"), end)
        assertFalse(m.active)
    }

    @Test fun abortedSequenceIsAutoClosedAndNamesTheStepAndKeepsTheTally() {
        val m = marker(); m.start(1, "HIGH"); now += 100_000
        OpenIrLogger.i("thermalmaster", "Gain command: LOW"); OpenIrLogger.i("thermalmaster", "Gain transition HIGH -> LOW")
        now += 50_000
        m.close(9, "LOW", autoClosed = true, scene = "Sequence aborted at step 2/4 (camera not streaming for 15 s)")
        val end = lines().last().message
        assertTrue(end.contains("autoClosed=true") && end.contains("Sequence aborted at step 2/4"), end)
        assertTrue(end.contains("gainCommands=1") && end.contains("gainTransitions=1"), "per-subject tally survives an abort: $end")
    }

    @Test fun demoRunsAreTaggedOnStartAndEndButHardwareRunsAreNot() {
        val tag = com.openir.diag.SimulatedData.TAG
        val m = marker(); m.simulated = true
        m.start(1, "HIGH"); now += 1_000; m.close(2, "HIGH", autoClosed = false, scene = "sequence=complete steps=4/4")
        val l = lines()
        assertTrue(l[0].message.startsWith("Subject #1 START at ") && l[0].message.contains("(UTC) $tag"), l[0].message)
        assertTrue(l[1].message.contains("autoClosed=false $tag sequence=complete"), l[1].message)
        m.simulated = false; now += 1_000; m.start(3, "HIGH"); now += 1_000; m.close(4, "HIGH")
        assertTrue(lines().drop(2).none { it.message.contains(tag) }, "switching back to hardware drops the tag")
    }

    @Test fun markersAreRecordedInsideAManualCapture() {
        OpenIrLogger.startCapture(emptyList())
        val m = marker(); m.start(5, "HIGH"); now += 100; m.close(6, "HIGH")
        val frozen = OpenIrLogger.endCapture()!!
        assertEquals(2, frozen.entries.count { it.tag == "Subject" })
    }

    @Test fun markersCarrySceneAndPerSubjectEventCounts() {
        val m = marker()
        m.tap(1, "HIGH", scene = "scene raw min=100 mean=150 max=200"); now += 1_000
        OpenIrLogger.i("thermalmaster", "Frame-counter stall #1 ended: 18 frames"); OpenIrLogger.i("thermalmaster", "Frame-counter stall #2 ended: 18 frames")
        OpenIrLogger.i("thermalmaster", "Gain command: LOW"); OpenIrLogger.w("thermalmaster", "something odd"); now += 1_000
        m.tap(9, "LOW", scene = "scene raw min=90 mean=140 max=190")
        val l = lines()
        assertTrue(l[0].message.endsWith("scene raw min=100 mean=150 max=200"), l[0].message)
        assertTrue(l[1].message.contains("scene raw min=90 mean=140 max=190") && l[1].message.contains("stalls=2") && l[1].message.contains("gainCommands=1") && l[1].message.contains("warnings=1"), l[1].message)
    }
}
