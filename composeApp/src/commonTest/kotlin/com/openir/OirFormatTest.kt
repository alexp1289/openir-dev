package com.openir

import com.openir.core.OirFormat
import com.openir.core.OirFormatException
import com.openir.core.OirSnapshotSource
import com.openir.core.OirsFrameSource
import com.openir.core.openFrameSource
import com.openir.device.CameraDriverRegistry
import com.openir.device.GainMode
import com.openir.platform.RandomAccessInput
import com.openir.ui.OirFile
import com.openir.ui.OirStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** In-memory file that also counts the bytes read, to prove the index scan never loads matrices. */
class MemInput(val bytes: ByteArray) : RandomAccessInput {
    override val size get() = bytes.size.toLong()
    var bytesRead = 0L; var closed = false
    override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val n = minOf(length.toLong(), size - position).toInt()
        bytes.copyInto(dst, offset, position.toInt(), position.toInt() + n); bytesRead += n; return n
    }
    override fun close() { closed = true }
}

class OirFormatTest {
    private val profiles = CameraDriverRegistry.Default.profiles
    private val p = profiles.first { !it.isSimulated }
    private fun matrix(seed: Int) = IntArray(p.pixelCount) { (seed * 100 + it) and 0xFFFF }
    private fun sequence(n: Int, stepMs: Long = 40, tail: ByteArray = ByteArray(0)): ByteArray {
        var out = OirStream.header(p)
        for (k in 0 until n) out += OirStream.record(k * stepMs, if (k % 2 == 0) GainMode.HIGH else GainMode.LOW, matrix(k))
        return out + tail
    }

    @Test fun snapshotRoundTrip() {
        val m = matrix(7)
        val src = OirSnapshotSource.open("a.oir", MemInput(OirFile.encode(p, GainMode.LOW, m)), profiles)
        val f = src.frameAt(0)
        assertEquals(p.id, f.profile.id); assertEquals(GainMode.LOW, f.gain); assertContentEquals(m, f.raw)
        assertSame(f, src.frameAt(0)) // the same immutable frame: caches keep hitting while the user analyses a still
    }

    @Test fun sequenceIndexReadsOnlyThePrefixes() {
        val bytes = sequence(50)
        val input = MemInput(bytes)
        val h = OirFormat.readHeader(input)
        val before = input.bytesRead
        val idx = OirFormat.scanIndex(input, h)
        assertEquals(50, idx.frameCount); assertEquals(49 * 40L, idx.durationMs); assertEquals(0L, idx.truncatedBytes)
        assertEquals(GainMode.HIGH, idx.gainOf(0)); assertEquals(GainMode.LOW, idx.gainOf(1))
        assertEquals(50L * OirFormat.FRAME_PREFIX, input.bytesRead - before) // 5 bytes per frame, no matrix decoded
        assertTrue(input.bytesRead < bytes.size / 20)
    }

    @Test fun framesDecodeRandomAccessAndAreFreshArrays() {
        val src = OirsFrameSource.open("a.oirs", MemInput(sequence(10)), profiles)
        assertEquals(10, src.frameCount); assertEquals(p.nativeFps, src.fps)
        val a = src.frameAt(7); val b = src.frameAt(7)
        assertContentEquals(matrix(7), a.raw); assertEquals(GainMode.LOW, a.gain); assertEquals(7L, a.serial)
        assertNotSame(a.raw, b.raw) // published raw arrays are never reused (histogram worker / ROI / line caches key on identity)
        assertContentEquals(matrix(0), src.frameAt(0).raw) // backwards seek
        assertContentEquals(matrix(9), src.frameAt(99).raw) // clamped
    }

    @Test fun truncatedTailKeepsEveryCompleteFrame() {
        val src = OirsFrameSource.open("a.oirs", MemInput(sequence(5, tail = ByteArray(1000))), profiles)
        assertEquals(5, src.frameCount); assertEquals(1000L, src.index.truncatedBytes)
    }

    @Test fun timestampsNeverRunBackwards() {
        var b = OirStream.header(p)
        for (t in longArrayOf(0, 40, 20, 80)) b += OirStream.record(t, GainMode.HIGH, matrix(0))
        val idx = OirsFrameSource.open("a.oirs", MemInput(b), profiles).index
        assertContentEquals(longArrayOf(0, 40, 40, 80), idx.ptsMs)
    }

    @Test fun rotatedFilesGetTheTransposedProfile() {
        val t = p.transposed()
        val bytes = OirFile.encode(t, GainMode.HIGH, IntArray(t.pixelCount))
        val f = OirSnapshotSource.open("r.oir", MemInput(bytes), profiles).frameAt(0)
        assertEquals(p.height, f.profile.width); assertEquals(p.width, f.profile.height)
    }

    @Test fun revisionTwoHeaderIsSkippedAndNotesExposed() {
        val v1 = OirFile.encode(p, GainMode.HIGH, matrix(3))
        val hdr = OirFormat.readHeader(MemInput(v1))
        val notes = "emissivity=0.90".encodeToByteArray()
        val v2 = "OIR2".encodeToByteArray() + v1.copyOfRange(4, hdr.dataOffset.toInt()) + byteArrayOf(notes.size.toByte(), 0) + notes + v1.copyOfRange(hdr.dataOffset.toInt(), v1.size)
        val h2 = OirFormat.readHeader(MemInput(v2))
        assertEquals(2, h2.revision); assertEquals("emissivity=0.90", h2.notes)
        assertContentEquals(matrix(3), OirSnapshotSource.open("v2.oir", MemInput(v2), profiles).frameAt(0).raw)
    }

    @Test fun badFilesGiveReadableErrors() {
        fun msg(b: ByteArray, name: String = "x.oir") = assertFailsWith<OirFormatException> { openFrameSource(name, MemInput(b), profiles) }.message!!
        assertTrue(msg(byteArrayOf(1, 2)).contains("too short"))
        assertTrue(msg("PNG!xxxxxxxx".encodeToByteArray()).contains("unknown format"))
        assertTrue(msg(OirFile.encode(p, GainMode.HIGH, matrix(0)).copyOf(40)).contains("cut short"))
        assertTrue(msg(OirStream.header(p), "x.oirs").contains("no complete frames"))
        val w = p.width; val h = p.height
        val alien = "OIR1".encodeToByteArray() + byteArrayOf(3) + "zzz".encodeToByteArray() +
            byteArrayOf(w.toByte(), (w shr 8).toByte(), h.toByte(), (h shr 8).toByte(), 0) + ByteArray(p.pixelCount * 2)
        assertTrue(msg(alien).contains("Unknown camera model"))
        val wrongSize = OirFile.encode(p, GainMode.HIGH, matrix(0)).also { it[5 + p.id.length] = 1; it[6 + p.id.length] = 0 } // width 1
        assertTrue(msg(wrongSize).contains("must be"))
    }

    @Test fun inputIsClosedWhenOpeningFails() {
        val input = MemInput(OirStream.header(p))
        assertFailsWith<OirFormatException> { openFrameSource("x.oirs", input, profiles) }
        assertTrue(input.closed)
        val ok = MemInput(OirFile.encode(p, GainMode.HIGH, matrix(0)))
        openFrameSource("x.oir", ok, profiles); assertTrue(ok.closed) // a snapshot is fully decoded, so its file handle is released at once
    }
}
