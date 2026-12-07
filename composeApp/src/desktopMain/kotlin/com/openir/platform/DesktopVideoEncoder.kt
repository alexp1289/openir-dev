package com.openir.platform

import com.openir.core.AudioTimeline
import com.openir.core.SampleInterleaver
import com.openir.diag.DiagnosticLogger
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameRecorder
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.image.BufferedImage
import java.nio.ShortBuffer

/**
 * MP4 via JavaCV (LGPL-only FFmpeg build) on Windows and Linux. Writes straight to the chosen file path.
 * Encodes H.264 with `libopenh264` (BSD-2-Clause) at a high bitrate; the GPL-licensed `libx264` is not used or
 * shipped. If `libopenh264` is unavailable in the FFmpeg build on this platform, falls back to high-quality MJPEG.
 *
 * Optional microphone narration (AAC, default input device) uses the same sync model as Android: one monotonic reference clock
 * (`System.nanoTime()`, read when recording starts) stamps video frames at capture ([captureTimeUs]); audio is a gap-free
 * [AudioTimeline] repaired with silence on lost data; and both are fed to the recorder through a [SampleInterleaver] in global
 * timestamp order. FFmpeg numbers audio by sample count, so the timeline's leading silence is what places it on the clock.
 * A microphone that stops delivering for [AUDIO_STALL_US] is dropped and the recording continues as video-only.
 */
class DesktopVideoEncoder(private val inputFactory: () -> DesktopAudioInput = { JavaSoundInput() }) : VideoEncoder {
    private var rec: FFmpegFrameRecorder? = null
    private var image: BufferedImage? = null
    private val converter = Java2DFrameConverter()
    private var w = 0
    private var h = 0
    private var fps = 0
    private var path = ""

    // Narration state. [lock] guards the recorder and the interleaver (video and audio threads both pump it).
    private val lock = Any()
    private var failure: Throwable? = null
    private var broken = false
    private var lastPts = 0L
    private var lastSlot = -1L
    private var audioInput: DesktopAudioInput? = null
    private var audioThread: Thread? = null
    @Volatile private var audioStop = false
    @Volatile private var audioAbandoned = false
    @Volatile private var audioEndUs = Long.MAX_VALUE
    @Volatile private var startNanos = 0L
    private val ordered = SampleInterleaver<() -> Unit>(2, setOf(VIDEO), clockUs = { System.nanoTime() / 1000 }) { _, _, job ->
        // Jobs run on whichever thread pumps; keep the first error for the video side to report instead of killing the audio thread.
        try { job() } catch (t: Throwable) { if (failure == null) failure = t }
    }

    /** Codec actually in use ("libopenh264" or "mjpeg"); exposed for diagnostics/tests. */
    var activeCodec: String = ""
        private set

    override fun start(width: Int, height: Int, fps: Int, output: StorageOutput) {
        path = output.filePath ?: error("Video output must be a file path")
        w = width; h = height; this.fps = fps
        image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val h264 = runCatching { open(path, width, height, fps, openH264 = true, audio = false) }
        val r = h264.getOrNull() ?: run {
            DiagnosticLogger.w("Video", "libopenh264 unavailable (${h264.exceptionOrNull()?.message}); falling back to MJPEG")
            open(path, width, height, fps, openH264 = false, audio = false)
        }
        activeCodec = if (r.videoCodecName == "libopenh264") "libopenh264" else "mjpeg"
        rec = r
        startNanos = System.nanoTime()
    }

    private fun open(path: String, width: Int, height: Int, fps: Int, openH264: Boolean, audio: Boolean): FFmpegFrameRecorder {
        val r = FFmpegFrameRecorder(path, width, height, if (audio) 1 else 0)
        r.format = "mp4"
        r.frameRate = fps.toDouble()
        if (openH264) {
            r.videoCodecName = "libopenh264"
            r.videoCodec = avcodec.AV_CODEC_ID_H264
            r.pixelFormat = avutil.AV_PIX_FMT_YUV420P
            r.videoBitrate = H264_BITRATE
        } else {
            r.videoCodec = avcodec.AV_CODEC_ID_MJPEG
            r.pixelFormat = avutil.AV_PIX_FMT_YUVJ420P
            r.videoQuality = MJPEG_QSCALE
        }
        if (audio) {
            r.audioCodec = avcodec.AV_CODEC_ID_AAC
            r.sampleRate = JavaSoundInput.SAMPLE_RATE
            r.audioBitrate = AUDIO_BITRATE
        }
        try { r.start() } catch (t: Throwable) { runCatching { r.release() }; throw t }
        return r
    }

    private fun nowUs() = (System.nanoTime() - startNanos) / 1000

    override fun captureTimeUs(): Long = if (startNanos == 0L) -1 else nowUs()

    override fun addFrame(argb: IntArray, ptsUs: Long) {
        failure?.let { throw it }
        if (rec == null) { if (broken) error("Video recorder unavailable"); return }
        val img = image ?: return
        // FFmpegFrameRecorder maps a timestamp to a whole frame number; two frames that land on the same number make the muxer reject
        // "non monotonically increasing dts". Snap to the frame grid and always take a later slot than the previous frame (no frame is dropped).
        val slot = maxOf(Math.round(ptsUs.coerceAtLeast(0) * fps / 1_000_000.0), lastSlot + 1)
        lastSlot = slot
        val pts = (slot * 1_000_000L + fps - 1) / fps // ceil, so the recorder's own rounding lands back on [slot]
        lastPts = pts
        synchronized(lock) {
            ordered.offer(VIDEO, pts) {
                img.setRGB(0, 0, w, h, argb, 0, w)
                rec?.let { it.timestamp = pts; it.record(converter.convert(img)) }
            }
            ordered.pump()
        }
        abandonAudioIfStalled()
    }

    // ---- microphone narration ---------------------------------------------------------------------------------------

    override fun enableAudio(): Boolean {
        if (audioInput != null) return true
        val first = rec ?: return false
        val input = try { inputFactory().also { if (!it.open()) { it.close(); return false.also { DiagnosticLogger.i("Video", "No default microphone: recording silent video") } } } }
        catch (t: Throwable) { DiagnosticLogger.w("Video", "Microphone narration unavailable: ${t.message}"); return false }
        // The recorder has to know about the audio stream before it starts, so reopen it with an AAC track (same video codec).
        val withAudio = runCatching {
            runCatching { first.release() }
            open(path, w, h, fps, openH264 = activeCodec == "libopenh264", audio = true)
        }
        val r = withAudio.getOrNull()
        if (r == null) {
            DiagnosticLogger.w("Video", "Cannot add an audio track (${withAudio.exceptionOrNull()?.message}): recording silent video")
            input.close()
            rec = runCatching { open(path, w, h, fps, openH264 = activeCodec == "libopenh264", audio = false) }.getOrNull()
            if (rec == null) broken = true
            return false
        }
        synchronized(lock) { rec = r; audioInput = input; ordered.activate(AUDIO) }
        startNanos = System.nanoTime() // restart the reference after the (slow) reopen so video and audio share a fresh zero
        audioThread = Thread({ audioLoop(input) }, "openir-audio").also { it.isDaemon = true; it.start() }
        DiagnosticLogger.i("Video", "Microphone narration enabled (AAC ${JavaSoundInput.SAMPLE_RATE} Hz mono)")
        return true
    }

    private fun audioLoop(input: DesktopAudioInput) {
        val timeline = AudioTimeline(JavaSoundInput.SAMPLE_RATE)
        val chunk = ByteArray(CHUNK_BYTES)
        val silence = ByteArray(CHUNK_BYTES)
        try {
            input.start()
            var deadline = 0L
            while (!audioAbandoned) {
                // After stop, keep capturing until the audio timeline reaches the last video frame (bounded by a grace period).
                if (audioStop) {
                    if (deadline == 0L) deadline = System.nanoTime() + STOP_GRACE_NANOS
                    if (timeline.positionUs() >= audioEndUs || System.nanoTime() > deadline) break
                }
                // Poll instead of a blocking read, so a microphone that stops delivering can never hang this thread.
                val avail = input.available()
                if (avail < (if (audioStop) 2 else MIN_READ_BYTES)) { Thread.sleep(5); continue }
                val n = input.read(chunk, 0, minOf(avail, chunk.size) and 1.inv())
                if (n < 2) continue
                val samples = n / 2
                val step = timeline.plan(samples, nowUs())
                var gap = step.silence
                while (gap > 0) { // lost / late data becomes silence so the timeline stays continuous
                    val part = minOf(gap, silence.size / 2)
                    queueAudio(silence, 0, part * 2, timeline.positionUs())
                    timeline.advance(part); gap -= part
                }
                if (step.silence > 0 || step.drop > 0) DiagnosticLogger.w("Video", "Audio timeline corrected: +${step.silence} silent / -${step.drop} dropped samples")
                val keep = samples - step.drop
                if (keep > 0) { queueAudio(chunk, step.drop * 2, keep * 2, timeline.positionUs()); timeline.advance(keep) }
            }
        } catch (t: Throwable) {
            if (audioAbandoned) return
            DiagnosticLogger.w("Video", "Microphone recording stopped, the video continues without further sound: ${t.message}", t)
            synchronized(lock) { ordered.end(AUDIO); ordered.pump() }
        } finally { runCatching { input.stop() } }
    }

    private fun queueAudio(pcm: ByteArray, off: Int, len: Int, ptsUs: Long) {
        val sb = ShortBuffer.allocate(len / 2)
        for (i in 0 until len / 2) sb.put((((pcm[off + 2 * i + 1].toInt() shl 8) or (pcm[off + 2 * i].toInt() and 0xFF))).toShort())
        sb.flip()
        synchronized(lock) {
            ordered.offer(AUDIO, ptsUs) { rec?.recordSamples(JavaSoundInput.SAMPLE_RATE, 1, sb) }
            ordered.pump()
        }
    }

    /** A microphone that opens but delivers nothing would hold video back forever: drop it, flush the queued video, go on silently. */
    private fun abandonAudioIfStalled() {
        if (audioAbandoned || audioInput == null) return
        synchronized(lock) {
            if (!ordered.dropStalled(AUDIO, AUDIO_STALL_US)) return
            audioAbandoned = true
            DiagnosticLogger.w("Video", "Microphone delivered no audio for ${AUDIO_STALL_US / 1_000_000.0} s: continuing as video-only")
            ordered.pump()
        }
        audioStop = true; audioEndUs = 0
        audioInput?.stop()
    }

    /** Ends the audio thread without ever hanging: bounded join, then force-close the device to unstick a stuck read. */
    private fun stopAudio() {
        audioStop = true
        if (audioAbandoned) audioInput?.close() // aborting / dropped: release a read that may never return, no need to wait for it
        val t = audioThread
        if (t != null) {
            runCatching { t.join(STOP_GRACE_NANOS / 1_000_000 + 1_000) }
            if (t.isAlive) {
                audioAbandoned = true
                audioInput?.close()
                runCatching { t.interrupt(); t.join(1_000) }
            }
        }
        audioThread = null
        runCatching { audioInput?.close() }
        synchronized(lock) { ordered.end(AUDIO) }
    }

    override fun finish() {
        val r = rec
        try {
            if (r != null) {
                audioEndUs = lastPts // audio keeps going until it reaches the last video frame, so the tail is not cut off
                stopAudio()
                synchronized(lock) { ordered.end(VIDEO); ordered.pump() } // everything still queued, in timestamp order
            } else stopAudio()
        } finally {
            synchronized(lock) { rec = null }
            r?.let { runCatching { it.stop() }; runCatching { it.release() } }
        }
        failure?.let { failure = null; throw it }
    }

    override fun abort() {
        audioEndUs = 0; audioAbandoned = true
        stopAudio()
        val r = synchronized(lock) { rec.also { rec = null } } // queued, unwritten samples are discarded
        r?.let { runCatching { it.stop() }; runCatching { it.release() } }
        failure = null
    }

    private companion object {
        const val H264_BITRATE = 6_000_000
        const val MJPEG_QSCALE = 2.0
        const val AUDIO_BITRATE = 64_000
        const val VIDEO = 0
        const val AUDIO = 1
        const val CHUNK_BYTES = 8192          // ~93 ms
        const val MIN_READ_BYTES = 1764       // ~20 ms: read in reasonable slices
        /** No audio for this long (from start, or mid-recording) => the microphone is treated as dead. */
        const val AUDIO_STALL_US = 2_500_000L
        /** Longest the audio thread may keep recording after stop to catch up with the final video frame. */
        const val STOP_GRACE_NANOS = 3_000_000_000L
    }
}
