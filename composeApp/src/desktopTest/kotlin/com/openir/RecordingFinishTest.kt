package com.openir

import com.openir.device.GainMode
import com.openir.platform.FriendlyMessages
import com.openir.platform.PendingFinalizers
import com.openir.platform.StorageOutput
import com.openir.platform.VideoEncoder
import com.openir.ui.RecordingSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What happens to a recording when something goes wrong or the app closes: whatever was written is kept and finished. */
class RecordingFinishTest {
    private class Out(override val description: String = "Videos/test.mp4") : StorageOutput {
        override val filePath: String? = null
        @Volatile var finished = false; @Volatile var aborted = false; @Volatile var failWrites = false; @Volatile var failFinish = false
        var written = 0
        override fun write(bytes: ByteArray, offset: Int, length: Int) { if (failWrites) error("disk full"); written += length }
        override fun finish() { if (failFinish) error("close failed"); finished = true }
        override fun abort() { aborted = true }
    }

    private class Enc(val failAtFrame: Int = -1, val failFinish: Boolean = false) : VideoEncoder {
        @Volatile var frames = 0; @Volatile var finished = false; @Volatile var aborted = false
        override fun start(width: Int, height: Int, fps: Int, output: StorageOutput) {}
        override fun addFrame(argb: IntArray, ptsUs: Long) { if (frames + 1 == failAtFrame) error("encoder error"); frames++ }
        override fun finish() { finished = true; if (failFinish) error("trailer failed") }
        override fun abort() { aborted = true }
    }

    private fun frame(raw: IntArray? = null) = RecordingSession.Pending(IntArray(4), false, 0, raw, GainMode.HIGH)

    private fun session(enc: Enc, video: Out, data: Out?, scope: CoroutineScope = CoroutineScope(Dispatchers.Default)) =
        RecordingSession(enc, video, data, 2, 2, 1, scope)

    /** Offers [n] frames, waiting for the worker to take each so the 75-frame queue never matters. */
    private fun feed(s: RecordingSession, n: Int, raw: IntArray? = null) { repeat(n) { s.offer(frame(raw)); Thread.sleep(2) } }

    @Test fun anEncoderErrorKeepsTheFramesAlreadyRecorded() = runBlocking {
        val enc = Enc(failAtFrame = 3); val video = Out()
        val s = session(enc, video, null)
        feed(s, 6)
        val msg = withTimeout(5_000) { s.finish() }
        assertEquals(2, s.frames)
        assertTrue(enc.finished && video.finished, "the part that was recorded is finished and published")
        assertFalse(enc.aborted || video.aborted, "an error partway through must not delete the recording")
        assertTrue(msg.startsWith("Saved Videos/test.mp4 (2 frames)"), msg)
        assertTrue(msg.contains("stopped early") && msg.contains("kept"), msg)
    }

    @Test fun aRecordingWithNoFramesIsTheOnlyOneRemoved() = runBlocking {
        val enc = Enc(); val video = Out()
        val msg = withTimeout(5_000) { session(enc, video, null).finish() }
        assertTrue(enc.aborted && video.aborted && !video.finished)
        assertTrue(msg.startsWith("Recording failed"), msg)
    }

    @Test fun aFailingDataFileDoesNotEndTheVideo() = runBlocking {
        val enc = Enc(); val video = Out(); val data = Out("Videos/test.oirs").also { it.failWrites = true }
        val s = session(enc, video, data)
        feed(s, 5, raw = IntArray(4))
        val msg = withTimeout(5_000) { s.finish() }
        assertEquals(5, s.frames, "every frame still reaches the video")
        assertTrue(video.finished && data.finished && !data.aborted, "the data file is kept as far as it got")
        assertTrue(msg.contains("video is complete") && msg.contains("Videos/test.oirs"), msg)
    }

    @Test fun aFileThatCannotBeClosedCleanlyIsStillPublishedAndTheUserIsTold() = runBlocking {
        val enc = Enc(failFinish = true); val video = Out()
        val s = session(enc, video, null)
        feed(s, 3)
        val msg = withTimeout(5_000) { s.finish() }
        assertTrue(video.finished && !video.aborted, "the file is published, not deleted")
        assertTrue(msg.contains("couldn't finish the file cleanly"), msg)
    }

    @Test fun finishingStillCompletesWhenTheScreensScopeWasCanceledFirst() = runBlocking {
        val enc = Enc(); val video = Out()
        val screen = CoroutineScope(Job() + Dispatchers.Default)
        val s = session(enc, video, null, screen)
        feed(s, 4)
        screen.cancel() // the app is closing: its scope goes away before finishing starts
        val msg = withTimeout(5_000) { s.finish() }
        assertEquals(4, s.frames)
        assertTrue(enc.finished && video.finished, msg)
    }

    // ---- PendingFinalizers ----

    @Test fun aFinishingJobSurvivesItsCallersScopeBeingCanceled() = runBlocking {
        val f = PendingFinalizers(); val gate = CompletableDeferred<Unit>(); var done = false
        val caller = CoroutineScope(Job() + Dispatchers.Default)
        val d = f.launch { gate.await(); done = true; "ok" }
        caller.cancel()
        gate.complete(Unit)
        assertEquals("ok", withTimeout(5_000) { d.await() }); assertTrue(done)
    }

    @Test fun closingWaitsForUnfinishedWorkButOnlyUpToTheLimit() = runBlocking {
        val f = PendingFinalizers(); val gate = CompletableDeferred<Unit>()
        val d = f.launch { gate.await() }
        assertEquals(1, f.pendingCount)
        assertFalse(f.awaitAll(100), "stuck work is given up on after the limit")
        gate.complete(Unit); d.await()
        assertTrue(f.awaitAll(100)); assertEquals(0, f.pendingCount)
    }

    @Test fun shutdownHooksRunOnceEach() {
        val f = PendingFinalizers(); var n = 0
        f.onShutdown { n++ }; f.onShutdown { error("a failing hook must not stop the others") }; f.onShutdown { n += 10 }
        f.runShutdownHooks(); f.runShutdownHooks()
        assertEquals(11, n)
    }

    @Test fun theWordingFollowsTheCopyRules() {
        val all = listOf(FriendlyMessages.recordingStoppedEarly("a.mp4", 3, "x"), FriendlyMessages.recordingMaybeDamaged("a.mp4", 3, null), FriendlyMessages.recordingDataStopped("a.oirs"), FriendlyMessages.RECORDING_STOPPED_IN_BACKGROUND)
        for (m in all) { assertFalse(m.contains(" — ") || m.contains("..."), m); assertTrue(m.endsWith("."), m) }
    }
}
