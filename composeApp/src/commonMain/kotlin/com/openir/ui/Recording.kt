package com.openir.ui

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.platform.StorageOutput
import com.openir.platform.VideoEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** `.oirs` radiometric stream: "OIRS" | model id | width | height | fps, then per frame: uint32 ms | gain | uint16 matrix. */
object OirStream {
    fun header(profile: CameraDeviceProfile): ByteArray {
        val id = profile.id.encodeToByteArray()
        val out = ByteArray(4 + 1 + id.size + 2 + 2 + 1)
        "OIRS".encodeToByteArray().copyInto(out)
        out[4] = id.size.toByte(); id.copyInto(out, 5)
        var o = 5 + id.size
        out[o++] = profile.width.toByte(); out[o++] = (profile.width shr 8).toByte()
        out[o++] = profile.height.toByte(); out[o++] = (profile.height shr 8).toByte()
        out[o] = profile.nativeFps.toByte()
        return out
    }

    fun record(ptsMs: Long, gain: GainMode, raw: IntArray): ByteArray {
        val out = ByteArray(5 + raw.size * 2)
        for (k in 0 until 4) out[k] = (ptsMs shr (8 * k)).toByte()
        out[4] = gain.ordinal.toByte()
        for (i in raw.indices) { out[5 + 2 * i] = raw[i].toByte(); out[6 + 2 * i] = (raw[i] shr 8).toByte() }
        return out
    }
}

/** Integer nearest-neighbour upscale: every output pixel is a real sensor pixel (no invented detail). */
fun upscaleNearest(src: IntArray, w: Int, h: Int, k: Int): IntArray {
    val ow = w * k
    val out = IntArray(ow * h * k)
    for (y in 0 until h * k) {
        val sy = (y / k) * w
        val row = y * ow
        for (x in 0 until ow) out[row + x] = src[sy + x / k]
    }
    return out
}

/**
 * How much memory the recording queue may hold. A burn-in frame at 3x is about 1.8 MB, so a count limit alone could hold well over
 * 100 MB; this caps the bytes as well. At least one frame is always accepted so a very large frame can never wedge recording.
 * Two writers, each with its own field: the frame pump owns [added] and [peakBytes]; the encode worker owns [released].
 */
class RecordingBudget(private val maxBytes: Long = MAX_QUEUED_BYTES) {
    @kotlin.concurrent.Volatile private var added = 0L
    @kotlin.concurrent.Volatile private var released = 0L
    @kotlin.concurrent.Volatile var peakBytes = 0L; private set
    val queuedBytes: Long get() = (added - released).coerceAtLeast(0)

    /** Frame-pump side. False (nothing counted) when this frame would push the queue past the limit. */
    fun tryAdd(bytes: Long): Boolean {
        val q = queuedBytes
        if (q > 0 && q + bytes > maxBytes) return false
        added += bytes; if (q + bytes > peakBytes) peakBytes = q + bytes
        return true
    }
    /** Frame-pump side: the channel refused a frame [tryAdd] accepted. */
    fun undo(bytes: Long) { added -= bytes }
    /** Encode-worker side: a queued frame has been taken off the queue. */
    fun release(bytes: Long) { released += bytes }

    companion object { const val MAX_QUEUED_BYTES = 64L * 1024 * 1024 }
}

/**
 * One MP4 recording. The UI thread only copies/draws the frame; scaling, H.264 encoding and the optional
 * radiometric stream run on a background coroutine so recording never stalls the 25 Hz view.
 */
class RecordingSession(
    private val encoder: VideoEncoder,
    private val video: StorageOutput,
    private val radiometric: StorageOutput?,
    private val srcW: Int, private val srcH: Int, private val upscale: Int,
    scope: CoroutineScope,
) {
    class Pending(val pixels: IntArray, val needsScale: Boolean, var ptsUs: Long, val raw: IntArray?, val gain: GainMode)

    private val channel = Channel<Pending>(capacity = 75)
    /** Limits the queued pixels to a number of bytes (see [RecordingBudget]) on top of the 75-frame limit. */
    val budget = RecordingBudget()
    var dropped = 0; private set
    var frames = 0; private set
    /** Why the video stopped early (encoder or drive error); the frames written before it are kept. */
    private var failure: Throwable? = null
    /** Why the optional `.oirs` data file stopped; the video carries on without it. */
    private var dataFailure: Throwable? = null
    /** Timestamp (ms, frame pump clock) of the first recorded frame; -1 until it arrives. */
    var startMs = -1L

    // NonCancellable: the worker must drain what is queued and stop on its own when [finish] closes the channel, even if the
    // screen's scope is canceled first (the app closing), otherwise the file would never be finished.
    private val worker = scope.launch(Dispatchers.Default + NonCancellable) {
        try {
            for (p in channel) {
                budget.release(p.pixels.size * 4L)
                val px = if (p.needsScale) upscaleNearest(p.pixels, srcW, srcH, upscale) else p.pixels
                encoder.addFrame(px, p.ptsUs)
                frames++
                if (radiometric != null && p.raw != null && dataFailure == null) {
                    // One failed write ends only the data file. The video is the main result and keeps going.
                    try { radiometric.write(OirStream.record(p.ptsUs / 1000, p.gain, p.raw)) } catch (t: Throwable) { dataFailure = t }
                }
            }
        } catch (t: Throwable) { failure = t; channel.close() }
    }

    /** Called on the capture thread: the frame is stamped now (not when the encoder gets to it), on the encoder's reference clock. */
    fun offer(p: Pending) {
        val t = encoder.captureTimeUs()
        if (t >= 0) p.ptsUs = t
        val bytes = p.pixels.size * 4L
        if (!budget.tryAdd(bytes)) { dropped++; return }
        if (!channel.trySend(p).isSuccess) { budget.undo(bytes); dropped++ }
    }

    /**
     * Stops recording and returns a user-facing result message. Runs to the end even if the caller is canceled, and keeps
     * whatever was written: an error partway through never deletes the frames already recorded. Only a recording with no frames
     * at all is removed.
     */
    suspend fun finish(): String = withContext(NonCancellable) {
        channel.close()
        worker.join()
        val f = failure
        if (frames == 0) {
            runCatching { encoder.abort() }; runCatching { video.abort() }; runCatching { radiometric?.abort() }
            return@withContext "Recording failed: ${f?.message ?: "no frames captured"}." + com.openir.platform.FriendlyMessages.RECORDING_FAILED_HINT
        }
        // Close each piece on its own so one failure cannot stop the others from being saved.
        var closeError: Throwable? = null
        try { encoder.finish() } catch (t: Throwable) { closeError = t }
        try { video.finish() } catch (t: Throwable) { if (closeError == null) closeError = t }
        var dataLost = dataFailure != null
        if (radiometric != null) try { radiometric.finish() } catch (t: Throwable) { dataLost = true }
        val m = com.openir.platform.FriendlyMessages
        when {
            closeError != null -> m.recordingMaybeDamaged(video.description, frames, closeError.message)
            f != null -> m.recordingStoppedEarly(video.description, frames, f.message)
            dataLost && radiometric != null -> m.recordingDataStopped(radiometric.description)
            else -> "Saved ${video.description} ($frames frames${if (dropped > 0) ", $dropped skipped" else ""})." + (if (dropped > 0) m.DROPPED_FRAMES_HINT else "")
        }
    }
}

/**
 * True when an active recording must be finalised because the camera it was started on is gone (unplugged, swapped, or the
 * app fell back to Demo Mode / Idle). A watchdog reset keeps the same camera id, so the recording survives it.
 */
fun shouldStopRecording(recordingCameraId: String?, statusCameraId: String?) = recordingCameraId != null && recordingCameraId != statusCameraId
