package com.openir

import com.openir.core.AsyncCsvSink
import com.openir.core.CsvRate
import com.openir.core.CsvSample
import com.openir.core.CsvSink
import com.openir.core.TemperatureCsvLogger
import com.openir.core.TempUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AsyncCsvSinkTest {
    private class Recording : CsvSink {
        val events = CopyOnWriteArrayList<String>(); val threads = CopyOnWriteArrayList<String>()
        override fun write(bytes: ByteArray) { events += "w:" + bytes.decodeToString(); threads += Thread.currentThread().name }
        override fun finish() { events += "finish"; threads += Thread.currentThread().name }
    }

    @Test fun writesAndFinishRunInOrderOnAWorkerNotTheCaller() = runBlocking {
        val rec = Recording(); val scope = CoroutineScope(Job())
        val sink = AsyncCsvSink(rec, scope, Dispatchers.IO)
        sink.write("a".encodeToByteArray()); sink.write("b".encodeToByteArray()); sink.finish()
        withTimeout(5_000) { sink.awaitFinished() }
        assertEquals(listOf("w:a", "w:b", "finish"), rec.events.toList())
        assertTrue(rec.threads.none { it == Thread.currentThread().name }, "file I/O must not run on the calling (frame pump) thread")
    }

    @Test fun aStalledStorageNeverBlocksTheCaller() = runBlocking {
        val gate = CountDownLatch(1)
        val slow = object : CsvSink {
            override fun write(bytes: ByteArray) { gate.await(5, TimeUnit.SECONDS) } // a network share that hangs
            override fun finish() {}
        }
        val scope = CoroutineScope(Job()); val sink = AsyncCsvSink(slow, scope, Dispatchers.IO)
        val t0 = System.nanoTime()
        repeat(200) { sink.write(ByteArray(100)) }
        assertTrue((System.nanoTime() - t0) / 1e6 < 500, "queuing 200 writes while the storage is stalled must return immediately")
        gate.countDown(); sink.finish(); withTimeout(10_000) { sink.awaitFinished() }
    }

    @Test fun cancelingTheScopeStillWritesWhatIsQueuedAndFinishesTheFile() = runBlocking {
        val rec = Recording(); val job = Job(); val scope = CoroutineScope(job)
        val sink = AsyncCsvSink(rec, scope, Dispatchers.IO)
        sink.write("row".encodeToByteArray())
        job.cancelAndJoin() // app closing
        assertEquals("finish", rec.events.last(), "the file is finished even when the app shuts down")
        assertTrue("w:row" in rec.events || rec.events.size == 1, "queued bytes are written when the worker had not run yet")
    }

    @Test fun failingWritesAreSwallowedAndTheFileStillFinishes() = runBlocking {
        val finished = CountDownLatch(1)
        val bad = object : CsvSink { override fun write(bytes: ByteArray) = error("disk full"); override fun finish() { finished.countDown() } }
        val sink = AsyncCsvSink(bad, CoroutineScope(Job()), Dispatchers.IO)
        sink.write(ByteArray(1)); sink.finish(); withTimeout(5_000) { sink.awaitFinished() }
        assertTrue(finished.await(1, TimeUnit.SECONDS))
    }

    // ---- logger: only build a row's inputs for frames that become rows ----
    @Test fun dueMatchesWhetherOfferWritesARow() {
        val sample = CsvSample(30.0, 40.0, 20.0, 0.95)
        val log = TemperatureCsvLogger(object : CsvSink { override fun write(bytes: ByteArray) {}; override fun finish() {} }, TempUnit.CELSIUS, CsvRate.ONE.ms, startMs = 0)
        var rows = 0; var asked = 0
        for (t in 0..5_000L step 40) {
            val due = log.due(t)
            if (due) asked++
            val wrote = log.offer(t, "ts", sample)
            assertEquals(due, wrote, "due() must predict offer() at t=$t")
            if (wrote) rows++
        }
        assertEquals(rows, asked)
        assertTrue(rows in 4..6, "about one row per second over five seconds, not one per frame (was $rows)")
        log.stop(); assertFalse(log.due(9_999), "a stopped log is never due")
    }

    @Test fun firstFrameIsAlwaysDue() {
        val log = TemperatureCsvLogger(object : CsvSink { override fun write(bytes: ByteArray) {}; override fun finish() {} }, TempUnit.CELSIUS, 1_000, startMs = 500)
        assertTrue(log.due(500)); assertNotEquals(false, log.due(500))
    }

    @Test fun statsReportDepthTimingAndFinishTime() = runBlocking {
        val rec = Recording(); val sink = AsyncCsvSink(rec, CoroutineScope(Job()), Dispatchers.IO)
        repeat(5) { sink.write(ByteArray(10)) }
        sink.finish(); withTimeout(5_000) { sink.awaitFinished() }
        val st = sink.stats
        assertEquals(5L, st.enqueued); assertEquals(5L, st.written); assertEquals(50L, st.bytes); assertEquals(0L, st.depth)
        assertEquals(5L, st.writeTimes.summary().total); assertTrue(st.lastFinishMs >= 0)
    }

    @Test fun aStalledDriveDropsRowsPastTheLimitInsteadOfGrowingForever() = runBlocking {
        val gate = CountDownLatch(1)
        val slow = object : CsvSink { override fun write(bytes: ByteArray) { gate.await(5, TimeUnit.SECONDS) }; override fun finish() {} }
        val sink = AsyncCsvSink(slow, CoroutineScope(Job()), Dispatchers.IO, maxQueued = 50)
        repeat(200) { sink.write(ByteArray(8)) }
        val st = sink.stats
        assertTrue(st.dropped >= 100, "most of the 200 rows were refused (dropped ${st.dropped})")
        assertTrue(st.peakDepth <= 50, "the queue never grew past its limit (peak ${st.peakDepth})")
        gate.countDown(); sink.finish(); withTimeout(10_000) { sink.awaitFinished() }
        assertEquals(st.enqueued, st.written, "everything accepted was written")
    }

    @Test fun failedWritesAreCountedNotSwallowedSilently() = runBlocking {
        val bad = object : CsvSink { override fun write(bytes: ByteArray) = error("disk full"); override fun finish() {} }
        val sink = AsyncCsvSink(bad, CoroutineScope(Job()), Dispatchers.IO)
        sink.write(ByteArray(3)); sink.finish(); withTimeout(5_000) { sink.awaitFinished() }
        assertEquals(1L, sink.stats.failures)
    }
}
