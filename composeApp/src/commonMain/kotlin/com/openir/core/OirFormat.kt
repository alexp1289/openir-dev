package com.openir.core

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.platform.RandomAccessInput

/** A `.oir` / `.oirs` file that cannot be opened (bad magic, truncated header, unknown camera model, ...). The message is user-facing. */
class OirFormatException(message: String) : Exception(message)

/**
 * Pure reader for OpenIR's raw radiometric files; the writers are [com.openir.ui.OirFile] and [com.openir.ui.OirStream].
 *
 * ```
 * .oir  (OIR1): "OIR1"  | idLen u8 | id | width u16 | height u16 | gain u8            | width*height * u16-LE
 * .oirs (OIRS): "OIRS"  | idLen u8 | id | width u16 | height u16 | fps u8             | { ms u32 | gain u8 | width*height * u16-LE }*
 * ```
 * All integers are little-endian. A frame's `ms` is its capture time relative to the first frame.
 *
 * **Revision 2** ("OIR2" / "OIS2") is read-ready and backward compatible: the same fixed header, then `extLen u16` and `extLen` bytes of UTF-8
 * `key=value` lines (free-form notes such as emissivity), and then the same body as revision 1. Writers still emit revision 1; a reader that
 * understands both opens every file ever written. Unknown magic is rejected with a clear message and never guessed at.
 */
object OirFormat {
    const val MAGIC_OIR = "OIR1"; const val MAGIC_OIR2 = "OIR2"
    const val MAGIC_OIRS = "OIRS"; const val MAGIC_OIRS2 = "OIS2"
    /** Largest sensor edge accepted; guards allocation against a corrupt header. */
    const val MAX_EDGE = 4096
    /** Bytes in front of every `.oirs` frame matrix: `ms u32` + `gain u8`. */
    const val FRAME_PREFIX = 5

    enum class Kind { SNAPSHOT, SEQUENCE }

    /**
     * Parsed fixed header. [gainOrdinal] is the snapshot's gain (-1 for a sequence, whose frames carry their own); [fps] is the sequence's
     * recorded rate (0 for a snapshot). [dataOffset] is where the body starts.
     */
    class Header(
        val kind: Kind, val revision: Int, val modelId: String, val width: Int, val height: Int,
        val gainOrdinal: Int, val fps: Int, val notes: String, val dataOffset: Long,
    ) {
        val matrixBytes: Int get() = width * height * 2
        /** Bytes of one `.oirs` frame record (prefix + matrix). */
        val frameBytes: Int get() = FRAME_PREFIX + matrixBytes
    }

    /** Frame table of a `.oirs`: capture time and gain of every frame, found by reading 5 bytes per frame (no matrices are decoded or kept). */
    class Index(val header: Header, val ptsMs: LongArray, val gains: ByteArray, val truncatedBytes: Long) {
        val frameCount: Int get() = ptsMs.size
        val durationMs: Long get() = if (ptsMs.isEmpty()) 0 else ptsMs[ptsMs.size - 1]
        /** File offset of frame [i]'s record. */
        fun offsetOf(i: Int): Long = header.dataOffset + i.toLong() * header.frameBytes
        fun gainOf(i: Int): GainMode = GainMode.entries.getOrElse(gains[i].toInt()) { GainMode.HIGH }
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    /** Reads exactly [length] bytes at [position]; false when the file ends first. */
    fun readFully(src: RandomAccessInput, position: Long, dst: ByteArray, length: Int = dst.size): Boolean {
        var done = 0
        while (done < length) {
            val n = src.readAt(position + done, dst, done, length - done)
            if (n <= 0) return false
            done += n
        }
        return true
    }

    fun readHeader(src: RandomAccessInput): Header {
        val head = ByteArray(5)
        if (!readFully(src, 0, head)) throw OirFormatException("Not an OpenIR radiometric file (too short)")
        val magic = head.copyOfRange(0, 4).decodeToString()
        val (kind, revision) = when (magic) {
            MAGIC_OIR -> Kind.SNAPSHOT to 1; MAGIC_OIR2 -> Kind.SNAPSHOT to 2
            MAGIC_OIRS -> Kind.SEQUENCE to 1; MAGIC_OIRS2 -> Kind.SEQUENCE to 2
            else -> throw OirFormatException("Not an OpenIR radiometric file (unknown format “${magic.filter { it in ' '..'~' }}”)")
        }
        val idLen = head[4].toInt() and 0xFF
        if (idLen == 0) throw OirFormatException("Corrupt file: empty camera model")
        val rest = ByteArray(idLen + 5 + if (revision >= 2) 2 else 0)
        if (!readFully(src, 5, rest)) throw OirFormatException("Corrupt file: header is cut short")
        val id = rest.copyOfRange(0, idLen).decodeToString()
        val w = u16(rest, idLen); val h = u16(rest, idLen + 2)
        val last = rest[idLen + 4].toInt() and 0xFF
        if (w !in 1..MAX_EDGE || h !in 1..MAX_EDGE) throw OirFormatException("Corrupt file: implausible size ${w}x$h")
        var offset = 5L + idLen + 5
        var notes = ""
        if (revision >= 2) {
            val extLen = u16(rest, idLen + 5)
            val ext = ByteArray(extLen)
            if (!readFully(src, offset + 2, ext, extLen)) throw OirFormatException("Corrupt file: extension block is cut short")
            notes = ext.decodeToString(); offset += 2 + extLen
        }
        val h0 = Header(kind, revision, id, w, h, if (kind == Kind.SNAPSHOT) last else -1, if (kind == Kind.SEQUENCE) last else 0, notes, offset)
        if (kind == Kind.SNAPSHOT && src.size - offset < h0.matrixBytes) throw OirFormatException("Corrupt file: the raw matrix is cut short")
        return h0
    }

    /**
     * Fast index scan: reads the 5-byte prefix of each frame record (one tiny read per frame, no matrix decoded, nothing but the two index
     * arrays kept). A partial last record (a recording cut by a crash or full disk) is ignored and reported via [Index.truncatedBytes];
     * every complete frame before it stays playable. Capture times are forced non-decreasing so a damaged stamp can never run time backwards.
     */
    fun scanIndex(src: RandomAccessInput, header: Header): Index {
        if (header.kind != Kind.SEQUENCE) throw OirFormatException("Not a .oirs sequence")
        val body = src.size - header.dataOffset
        val stride = header.frameBytes.toLong()
        val n = (body / stride).toInt().coerceAtLeast(0)
        val pts = LongArray(n); val gains = ByteArray(n)
        val prefix = ByteArray(FRAME_PREFIX)
        var prev = 0L
        for (i in 0 until n) {
            if (!readFully(src, header.dataOffset + i * stride, prefix)) throw OirFormatException("Read error while indexing frame ${i + 1}")
            var t = 0L
            for (k in 0 until 4) t = t or ((prefix[k].toLong() and 0xFF) shl (8 * k))
            if (t < prev) t = prev
            pts[i] = t; prev = t; gains[i] = prefix[4]
        }
        return Index(header, pts, gains, (body - n * stride).coerceAtLeast(0))
    }

    /** Decodes one raw matrix (little-endian u16) from [bytes] starting at [offset] into a fresh array (published frames are never modified, see HistogramEngine). */
    fun decodeMatrix(bytes: ByteArray, offset: Int, pixels: Int): IntArray {
        val out = IntArray(pixels)
        var o = offset
        for (i in 0 until pixels) { out[i] = (bytes[o].toInt() and 0xFF) or ((bytes[o + 1].toInt() and 0xFF) shl 8); o += 2 }
        return out
    }

    /**
     * Finds the sensor profile a file was recorded with, from the registry alone (no camera model is named here). A 90 / 270 degree file
     * stores the transposed size and gets the transposed profile; any other size mismatch is refused rather than mis-measured.
     */
    fun resolveProfile(header: Header, profiles: List<CameraDeviceProfile>): CameraDeviceProfile {
        val p = profiles.firstOrNull { it.id == header.modelId }
            ?: throw OirFormatException("Unknown camera model “${header.modelId}”: no driver for it is installed in this version")
        return when {
            p.width == header.width && p.height == header.height -> p
            p.width == header.height && p.height == header.width -> p.transposed()
            else -> throw OirFormatException("${p.displayName} files must be ${p.width}x${p.height}, this one is ${header.width}x${header.height}")
        }
    }
}
