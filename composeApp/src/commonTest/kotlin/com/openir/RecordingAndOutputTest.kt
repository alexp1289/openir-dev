package com.openir

import com.openir.platform.BufferedStorageOutput
import com.openir.platform.FriendlyMessages
import com.openir.platform.StorageOutput
import com.openir.ui.RecordingBudget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeOutput : StorageOutput {
    val writes = ArrayList<ByteArray>(); var finished = false; var aborted = false; var failNext = false
    override val description = "fake.oirs"; override val filePath: String? = null
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (failNext) error("disk full")
        writes += bytes.copyOfRange(offset, offset + length)
    }
    override fun finish() { finished = true }
    override fun abort() { aborted = true }
    val all: ByteArray get() = writes.fold(ByteArray(0)) { a, b -> a + b }
}

class RecordingAndOutputTest {
    // ---- byte budget ----
    @Test fun budgetRefusesFramesPastTheLimitButAlwaysAcceptsTheFirst() {
        val b = RecordingBudget(maxBytes = 100)
        assertTrue(b.tryAdd(500), "an oversize frame is accepted when nothing is queued, so recording can never wedge")
        assertFalse(b.tryAdd(1), "but nothing more until it is taken off the queue")
        b.release(500); assertEquals(0L, b.queuedBytes)
        assertTrue(b.tryAdd(60)); assertTrue(b.tryAdd(40)); assertFalse(b.tryAdd(1))
        assertEquals(500L, b.peakBytes, "the peak includes the oversize frame")
        b.undo(40); assertEquals(60L, b.queuedBytes)
    }

    @Test fun defaultBudgetHoldsAboutThirtySixBurnInFramesNotSeventyFive() {
        val frame = 768L * 576 * 4 // a 3x burn-in frame of a 256x192 sensor
        val b = RecordingBudget(); var n = 0
        while (b.tryAdd(frame)) n++
        assertTrue(n in 30..40, "accepted $n frames")
        val small = RecordingBudget(); var m = 0; val native = 256L * 192 * 4
        while (m < 75 && small.tryAdd(native)) m++
        assertEquals(75, m, "native-size frames still reach the 75-frame limit")
    }

    // ---- buffered output ----
    @Test fun smallWritesAreBatchedAndNothingIsLostOrReordered() {
        val out = FakeOutput(); var now = 0L
        val b = BufferedStorageOutput(out, bufferBytes = 100, flushIntervalMs = 1_000, nowMs = { now })
        val expected = ArrayList<Byte>()
        repeat(40) { i -> val rec = ByteArray(10) { (i * 10 + it).toByte() }; rec.forEach { expected += it }; b.write(rec); now += 10 }
        b.finish()
        assertTrue(out.writes.size <= 6, "400 bytes in 10-byte records became ${out.writes.size} writes")
        assertTrue(out.writes.all { it.size <= 100 })
        assertEquals(expected, out.all.toList()); assertTrue(out.finished)
    }

    @Test fun waitingBytesAreWrittenOnceTheIntervalHasPassed() {
        val out = FakeOutput(); var now = 0L
        val b = BufferedStorageOutput(out, bufferBytes = 1_000_000, flushIntervalMs = 2_000, nowMs = { now })
        b.write(ByteArray(10)); assertEquals(0, out.writes.size)
        now = 1_999; b.write(ByteArray(10)); assertEquals(0, out.writes.size)
        now = 2_000; b.write(ByteArray(10)); assertEquals(1, out.writes.size); assertEquals(30, out.writes[0].size)
    }

    @Test fun aRecordLargerThanTheBufferGoesStraightThroughInOrder() {
        val out = FakeOutput(); val b = BufferedStorageOutput(out, bufferBytes = 8, flushIntervalMs = 1_000_000, nowMs = { 0 })
        b.write(byteArrayOf(1, 2)); b.write(ByteArray(20) { 9 }); b.finish()
        assertEquals(listOf<Byte>(1, 2) + List(20) { 9.toByte() }, out.all.toList())
    }

    @Test fun abortDiscardsAndAFailingTargetStillThrows() {
        val out = FakeOutput(); val b = BufferedStorageOutput(out, bufferBytes = 100, flushIntervalMs = 1_000, nowMs = { 0 })
        b.write(ByteArray(10)); b.abort(); assertTrue(out.aborted); assertEquals(0, out.writes.size)
        val bad = FakeOutput().apply { failNext = true }
        val b2 = BufferedStorageOutput(bad, bufferBytes = 100, flushIntervalMs = 1_000, nowMs = { 0 })
        b2.write(ByteArray(10)); assertFailsWith<IllegalStateException> { b2.finish() }
    }

    // ---- CSV loss message ----
    @Test fun csvLossMessageSaysWhatHappenedAndWhatToDo() {
        val m = FriendlyMessages.csvSavedWithLosses("CSV/openir_temp.csv", 120, 3)
        assertTrue("3 rows couldn't be written" in m && "120 samples" in m && "free space" in m, m)
        assertTrue("1 row couldn't" in FriendlyMessages.csvSavedWithLosses("x", 5, 1))
    }
}
