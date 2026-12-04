package com.openirstudio

import com.openirstudio.platform.DesktopVideoEncoder
import com.openirstudio.platform.StorageOutput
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
}
