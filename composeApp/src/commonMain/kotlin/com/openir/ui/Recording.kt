package com.openir.ui

import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.platform.StorageOutput
import com.openir.platform.VideoEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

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
    var dropped = 0; private set
    var frames = 0; private set
    private var failure: Throwable? = null
    /** Timestamp (ms, frame pump clock) of the first recorded frame; -1 until it arrives. */
    var startMs = -1L

    private val worker = scope.launch(Dispatchers.Default) {
        try {
            for (p in channel) {
                val px = if (p.needsScale) upscaleNearest(p.pixels, srcW, srcH, upscale) else p.pixels
                encoder.addFrame(px, p.ptsUs)
                if (radiometric != null && p.raw != null) radiometric.write(OirStream.record(p.ptsUs / 1000, p.gain, p.raw))
                frames++
            }
        } catch (t: Throwable) { failure = t; channel.close() }
    }

    /** Called on the capture thread: the frame is stamped now (not when the encoder gets to it), on the encoder's reference clock. */
    fun offer(p: Pending) {
        val t = encoder.captureTimeUs()
        if (t >= 0) p.ptsUs = t
        if (!channel.trySend(p).isSuccess) dropped++ }

    /** Stops recording and returns a user-facing result message. */
    suspend fun finish(): String {
        channel.close()
        worker.join()
        val f = failure
        if (f != null || frames == 0) {
            runCatching { encoder.abort() }; video.abort(); radiometric?.abort()
            return "Recording failed: ${f?.message ?: "no frames captured"}." + com.openir.platform.FriendlyMessages.RECORDING_FAILED_HINT
        }
        return try {
            encoder.finish(); video.finish(); radiometric?.finish()
            "Saved ${video.description} ($frames frames${if (dropped > 0) ", $dropped skipped" else ""})." + (if (dropped > 0) com.openir.platform.FriendlyMessages.DROPPED_FRAMES_HINT else "")
        } catch (t: Throwable) {
            video.abort(); radiometric?.abort()
            "Recording failed: ${t.message}." + com.openir.platform.FriendlyMessages.RECORDING_FAILED_HINT
        }
    }
}

/**
 * True when an active recording must be finalised because the camera it was started on is gone (unplugged, swapped, or the
 * app fell back to Demo Mode / Idle). A watchdog reset keeps the same camera id, so the recording survives it.
 */
fun shouldStopRecording(recordingCameraId: String?, statusCameraId: String?) = recordingCameraId != null && recordingCameraId != statusCameraId
