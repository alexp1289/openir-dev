package com.openir

import com.openir.platform.DesktopAudioInput
import com.openir.platform.DesktopVideoEncoder
import com.openir.platform.StorageOutput
import org.bytedeco.javacv.FFmpegFrameGrabber
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopNarrationTest {
    private val w = 64
    private val h = 48
    private val px = IntArray(w * h) { 0xFF336699.toInt() }

    private fun output(f: File) = object : StorageOutput {
        override val description: String = f.name
        override val filePath: String? = f.absolutePath
        override fun write(bytes: ByteArray, offset: Int, length: Int) {}
        override fun finish() {}
        override fun abort() {}
    }

    /** A microphone that produces a 440 Hz tone in real time, like a healthy capture device. */
    private class LiveTone : DesktopAudioInput {
        private var t0 = 0L
        private var delivered = 0L
        override fun open() = true
        override fun start() { t0 = System.nanoTime() }
        private fun produced() = ((System.nanoTime() - t0) * 44_100L / 1_000_000_000L) * 2
        override fun available() = (produced() - delivered).toInt().coerceAtLeast(0)
        override fun read(buf: ByteArray, off: Int, len: Int): Int {
            val n = minOf(len, available()) and 1.inv()
            for (i in 0 until n / 2) {
                val s = (sin(2 * PI * 440 * ((delivered / 2 + i) / 44_100.0)) * 8000).toInt()
                buf[off + 2 * i] = s.toByte(); buf[off + 2 * i + 1] = (s shr 8).toByte()
            }
            delivered += n; return n
        }
        override fun stop() {}
        override fun close() {}
    }

    /** Opens fine but never delivers a single sample. */
    private class DeadMic : DesktopAudioInput {
        override fun open() = true
        override fun start() {}
        override fun available() = 0
        override fun read(buf: ByteArray, off: Int, len: Int) = 0
        override fun stop() {}
        override fun close() {}
    }

    /** Reports data but its read never returns until the device is closed (a hung driver). */
    private class HungMic : DesktopAudioInput {
        private val closed = CountDownLatch(1)
        override fun open() = true
        override fun start() {}
        override fun available() = 4096
        override fun read(buf: ByteArray, off: Int, len: Int): Int { closed.await(); throw IllegalStateException("line closed") }
        override fun stop() {}
        override fun close() { closed.countDown() }
    }

    private class NoMic : DesktopAudioInput {
        override fun open() = false
        override fun start() {}
        override fun available() = 0
        override fun read(buf: ByteArray, off: Int, len: Int) = -1
        override fun stop() {}
        override fun close() {}
    }

    /** Records [frames] genuine-rate frames stamped on the encoder clock, like RecordingSession does. */
    private fun record(enc: DesktopVideoEncoder, frames: Int) {
        val t0 = System.nanoTime()
        repeat(frames) { i ->
            val due = t0 + i * 40_000_000L
            while (System.nanoTime() < due) Thread.sleep(1)
            enc.addFrame(px, enc.captureTimeUs())
        }
    }

    private class Probe(val videoFrames: Int, val audioChannels: Int, val durationUs: Long)
    private fun probe(f: File): Probe = FFmpegFrameGrabber(f.absolutePath).use { g ->
        g.start()
        Probe(g.lengthInVideoFrames, g.audioChannels, g.lengthInTime).also { g.stop() }
    }

    @Test fun narratedRecordingHasAnAudioTrackThatMatchesTheVideo() {
        val f = File.createTempFile("openir-narr", ".mp4")
        val enc = DesktopVideoEncoder { LiveTone() }
        enc.start(w, h, 25, output(f))
        assertTrue(enc.enableAudio())
        record(enc, 100) // ~4 s
        enc.finish()
        val p = probe(f)
        assertEquals(1, p.audioChannels, "audio track muxed")
        assertTrue(p.videoFrames in 98..101, "frames ${p.videoFrames}")
        // audio keeps recording until the last video timestamp: the container is not truncated on either track
        assertTrue(p.durationUs in 3_700_000..4_500_000, "duration ${p.durationUs}")
        f.delete()
    }

    @Test fun missingMicrophoneFallsBackToSilentVideo() {
        val f = File.createTempFile("openir-nomic", ".mp4")
        val enc = DesktopVideoEncoder { NoMic() }
        enc.start(w, h, 25, output(f))
        assertTrue(!enc.enableAudio())
        record(enc, 25)
        enc.finish()
        val p = probe(f)
        assertEquals(0, p.audioChannels)
        assertTrue(p.videoFrames in 24..26, "frames ${p.videoFrames}")
        f.delete()
    }

    @Test fun silentMicrophoneIsDroppedAndEveryVideoFrameIsStillWritten() {
        val f = File.createTempFile("openir-dead", ".mp4")
        val enc = DesktopVideoEncoder { DeadMic() }
        enc.start(w, h, 25, output(f))
        assertTrue(enc.enableAudio())
        record(enc, 100) // ~4 s: longer than the 2.5 s stall limit
        val t = System.nanoTime()
        enc.finish()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3_000, "finish must not wait on a dead microphone")
        assertTrue(probe(f).videoFrames in 98..101, "no video lost to the stall")
        f.delete()
    }

    @Test fun hungMicrophoneCannotHangFinish() {
        val f = File.createTempFile("openir-hung", ".mp4")
        val enc = DesktopVideoEncoder { HungMic() }
        enc.start(w, h, 25, output(f))
        assertTrue(enc.enableAudio())
        record(enc, 25) // ~1 s: stall limit not reached, so finish itself has to cope
        val t = System.nanoTime()
        enc.finish()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 8_000, "finish took ${(System.nanoTime() - t) / 1_000_000} ms")
        f.delete()
    }

    @Test fun abortReturnsPromptlyEvenWithAHungMicrophone() {
        val f = File.createTempFile("openir-abort", ".mp4")
        val enc = DesktopVideoEncoder { HungMic() }
        enc.start(w, h, 25, output(f))
        assertTrue(enc.enableAudio())
        record(enc, 5)
        val t = System.nanoTime()
        enc.abort()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 4_000)
        f.delete()
    }
}
