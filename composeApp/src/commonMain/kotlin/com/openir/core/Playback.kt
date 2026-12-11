package com.openir.core

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.device.ThermalFrame
import com.openir.platform.RandomAccessInput

/**
 * Where frames come from while reviewing a file: the playback counterpart of the live camera's triple buffer. Camera-agnostic: everything
 * about the sensor comes from [profile], which the file's own model id resolved through the driver registry.
 */
interface FrameSource {
    val name: String
    val profile: CameraDeviceProfile
    val frameCount: Int
    /** Recorded rate (Hz) used for step timing; the profile's native rate when the file does not say. */
    val fps: Int
    /** Capture time of frame [index] in ms from the first frame (0 for a snapshot). */
    fun timeMs(index: Int): Long
    /**
     * Reads frame [index]. May block on I/O: call it off the UI thread. The returned frame owns a **fresh** `raw` array that is never
     * modified afterwards, because the histogram worker and the ROI / line caches treat `raw` as immutable and key on its identity.
     */
    fun frameAt(index: Int): ThermalFrame
    fun close()
}

val FrameSource.durationMs: Long get() = if (frameCount == 0) 0 else timeMs(frameCount - 1)
val FrameSource.isSequence: Boolean get() = frameCount > 1

/** A `.oir` snapshot: one frame, decoded once at open. */
class OirSnapshotSource(
    override val name: String, override val profile: CameraDeviceProfile, private val gain: GainMode, private val matrix: IntArray,
) : FrameSource {
    override val frameCount = 1
    override val fps get() = profile.nativeFps
    override fun timeMs(index: Int) = 0L
    // The same array is handed out each time (never mutated), so every cache keeps hitting while the user analyses the still.
    private val frame = ThermalFrame(profile, gain, matrix, 0L)
    override fun frameAt(index: Int) = frame
    override fun close() {}

    companion object {
        fun open(name: String, src: RandomAccessInput, profiles: List<CameraDeviceProfile>): OirSnapshotSource {
            val h = OirFormat.readHeader(src)
            if (h.kind != OirFormat.Kind.SNAPSHOT) throw OirFormatException("Not a .oir snapshot")
            val profile = OirFormat.resolveProfile(h, profiles)
            val bytes = ByteArray(h.matrixBytes)
            if (!OirFormat.readFully(src, h.dataOffset, bytes)) throw OirFormatException("Corrupt file: the raw matrix is cut short")
            val gain = GainMode.entries.getOrNull(h.gainOrdinal) ?: throw OirFormatException("Corrupt file: unknown gain mode ${h.gainOrdinal}")
            return OirSnapshotSource(name, profile, gain, OirFormat.decodeMatrix(bytes, 0, profile.pixelCount))
        }
    }
}

/**
 * A `.oirs` sequence read lazily: opening costs one pass over the 5-byte frame prefixes ([OirFormat.scanIndex]); a frame's matrix is read
 * and decoded only when it is shown. Memory is the index plus one reusable read buffer, regardless of recording length.
 */
class OirsFrameSource private constructor(
    override val name: String, override val profile: CameraDeviceProfile, private val src: RandomAccessInput, val index: OirFormat.Index,
) : FrameSource {
    override val frameCount get() = index.frameCount
    override val fps get() = index.header.fps.takeIf { it > 0 } ?: profile.nativeFps
    override fun timeMs(index: Int) = this.index.ptsMs[index]
    private val buffer = ByteArray(index.header.matrixBytes)

    @Synchronized override fun frameAt(index: Int): ThermalFrame {
        val i = index.coerceIn(0, frameCount - 1)
        if (!OirFormat.readFully(src, this.index.offsetOf(i) + OirFormat.FRAME_PREFIX, buffer)) throw OirFormatException("Read error at frame ${i + 1}")
        return ThermalFrame(profile, this.index.gainOf(i), OirFormat.decodeMatrix(buffer, 0, profile.pixelCount), i.toLong())
    }
    @Synchronized override fun close() { runCatching { src.close() } }

    companion object {
        /** Takes ownership of [src] (closed on failure and by [close]). */
        fun open(name: String, src: RandomAccessInput, profiles: List<CameraDeviceProfile>): OirsFrameSource = try {
            val h = OirFormat.readHeader(src)
            if (h.kind != OirFormat.Kind.SEQUENCE) throw OirFormatException("Not a .oirs sequence")
            val profile = OirFormat.resolveProfile(h, profiles)
            val idx = OirFormat.scanIndex(src, h)
            if (idx.frameCount == 0) throw OirFormatException("This recording contains no complete frames")
            OirsFrameSource(name, profile, src, idx)
        } catch (t: Throwable) { runCatching { src.close() }; throw t }
    }
}

/** Opens either kind from its [file] name's extension. Closes [src] on failure. */
fun openFrameSource(name: String, src: RandomAccessInput, profiles: List<CameraDeviceProfile>): FrameSource =
    if (name.substringAfterLast('.', "").equals("oirs", true)) OirsFrameSource.open(name, src, profiles)
    else try { OirSnapshotSource.open(name, src, profiles).also { src.close() } } catch (t: Throwable) { runCatching { src.close() }; throw t }

/**
 * Pure transport state machine (no Compose, no I/O): play / pause, speed, scrub, frame step and end-of-file. The UI pump feeds it elapsed
 * time and shows the frame at [index]; it never invents frames, so every frame shown is a genuine recorded one at its recorded time.
 */
class PlaybackTransport(private val times: LongArray) {
    constructor(source: FrameSource) : this(LongArray(source.frameCount) { source.timeMs(it) })

    val count: Int get() = times.size
    var index = 0; private set
    var playing = false; private set
    var speed = 1f; private set
    /** True once playback ran off the end (it stops on the last frame; Play then restarts from the beginning). */
    var ended = false; private set
    private var positionMs = 0.0

    val durationMs: Long get() = if (times.isEmpty()) 0 else times[times.size - 1]
    val timeMs: Long get() = if (times.isEmpty()) 0 else times[index]

    /** Greatest frame index whose time is <= [ms]. */
    fun indexAt(ms: Double): Int {
        if (times.isEmpty()) return 0
        var lo = 0; var hi = times.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (times[mid] <= ms) lo = mid else hi = mid - 1 }
        return lo
    }

    fun play() {
        if (count <= 1) return
        if (index >= count - 1) { index = 0; positionMs = 0.0 }
        playing = true; ended = false
    }
    fun pause() { playing = false }
    fun toggle() { if (playing) pause() else play() }
    fun setSpeed(s: Float) { if (SPEEDS.any { it == s }) speed = s }
    fun cycleSpeed() { speed = SPEEDS[(SPEEDS.indexOfFirst { it == speed } + 1) % SPEEDS.size] }

    /** Jumps to frame [i] (clamped). Keeps the play / pause state, so dragging a scrubber during play carries on from there. */
    fun seek(i: Int) { index = i.coerceIn(0, (count - 1).coerceAtLeast(0)); positionMs = times.getOrElse(index) { 0 }.toDouble(); ended = false }
    /** One frame forward / back; pauses (stepping is a paused-review action). */
    fun step(delta: Int) { pause(); seek(index + delta) }

    /** Advances by [dtMs] of wall-clock time at [speed]; returns true when [index] changed. Stops (paused, [ended]) on the last frame. */
    fun advance(dtMs: Long): Boolean {
        if (!playing || count <= 1) return false
        positionMs += dtMs.coerceIn(0, MAX_STEP_MS) * speed
        val before = index
        val i = indexAt(positionMs)
        index = i
        if (i >= count - 1 && positionMs >= durationMs) { playing = false; ended = true }
        return index != before
    }

    companion object {
        val SPEEDS = floatArrayOf(0.25f, 0.5f, 1f, 2f, 4f)
        /** A stalled pump (slow read, backgrounded app) never makes playback skip ahead by more than this in one tick. */
        const val MAX_STEP_MS = 250L
        fun label(speed: Float) = if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"
    }
}

/** "m:ss.t" clock text for the transport bar (pure, so it is unit-tested). */
fun playbackClock(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    return "${t / 60_000}:${((t / 1000) % 60).toString().padStart(2, '0')}.${(t % 1000) / 100}"
}
