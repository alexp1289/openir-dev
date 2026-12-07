package com.openir

import com.openir.platform.DesktopVideoEncoder
import com.openir.platform.StorageOutput
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopVideoEncoderTest {
    @Test fun encodesMp4WithoutGplCodec() {
        val f = File.createTempFile("openir", ".mp4")
        val out = object : StorageOutput {
            override val description: String = f.name
            override val filePath: String? = f.absolutePath
            override fun write(bytes: ByteArray, offset: Int, length: Int) {}
            override fun finish() {}
            override fun abort() {}
        }
        val enc = DesktopVideoEncoder()
        enc.start(256, 192, 25, out)
        repeat(10) { i -> enc.addFrame(IntArray(256 * 192) { (0xFF shl 24) or (((it + i * 7) and 0xFF) * 0x010101) }, i * 40_000L) }
        enc.finish()
        println("OPENIR_CODEC=${enc.activeCodec} size=${f.length()}")
        assertTrue(enc.activeCodec == "libopenh264" || enc.activeCodec == "mjpeg")
        assertTrue(f.length() > 1000)
        assertEquals("ftyp", f.inputStream().use { it.readNBytes(8).copyOfRange(4, 8).decodeToString() })
        f.delete()
    }

    /** Jittery capture clocks put several frames inside one frame period; every frame must still be written, none rejected by the muxer. */
    @Test fun framesCollidingOnTheSameFrameSlotAreStillAllWritten() {
        val f = File.createTempFile("openir-jitter", ".mp4")
        val out = object : StorageOutput {
            override val description: String = f.name
            override val filePath: String? = f.absolutePath
            override fun write(bytes: ByteArray, offset: Int, length: Int) {}
            override fun finish() {}
            override fun abort() {}
        }
        val enc = DesktopVideoEncoder()
        enc.start(64, 48, 25, out)
        val px = IntArray(64 * 48) { 0xFF336699.toInt() }
        val stamps = longArrayOf(0, 2_590_000, 2_610_000, 2_611_000, 2_612_000, 2_700_000, 2_700_000, 2_690_000)
        stamps.forEach { enc.addFrame(px, it) }
        enc.finish()
        org.bytedeco.javacv.FFmpegFrameGrabber(f.absolutePath).use { g ->
            g.start(); assertEquals(stamps.size, g.lengthInVideoFrames); g.stop()
        }
        f.delete()
    }
}
