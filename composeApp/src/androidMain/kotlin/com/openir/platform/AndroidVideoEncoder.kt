package com.openir.platform

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.SystemClock
import com.openir.core.AudioTimeline
import com.openir.core.SampleInterleaver
import com.openir.diag.DiagnosticLogger
import java.nio.ByteBuffer

/**
 * Hardware-accelerated H.264 (MediaCodec) into an MP4 (MediaMuxer) written straight to the chosen storage file descriptor.
 * Optionally muxes microphone narration (AudioRecord -> AAC-LC) as a second track.
 *
 * Sync model: one reference clock, [SystemClock.elapsedRealtimeNanos], read once when recording starts. Video frames are stamped
 * with `now - start` at capture time ([captureTimeUs]); audio PTS comes from a gap-free sample-count timeline ([AudioTimeline])
 * that is checked against the same clock and repaired with silence / dropped samples, never by shifting timestamps. Encoded
 * samples are released to the muxer in global timestamp order ([SampleInterleaver]). On stop, audio keeps recording until it
 * reaches the last video timestamp, then both encoders are drained with end-of-stream before the muxer is stopped.
 */
class AndroidVideoEncoder : VideoEncoder {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var muxerStarted = false

    // Both encoder threads write to the muxer; it only starts once every expected track has its format.
    private val lock = Any()
    private var expectAudio = false
    private var audioTrack = -1
    private class Sample(val data: ByteArray, val flags: Int)
    private val ordered = SampleInterleaver<Sample>(2, setOf(VIDEO), clockUs = { SystemClock.elapsedRealtimeNanos() / 1000 }) { trackId, ptsUs, smp ->
        val idx = if (trackId == VIDEO) track else audioTrack
        val bi = MediaCodec.BufferInfo().apply { set(0, smp.data.size, ptsUs, smp.flags) }
        muxer?.writeSampleData(idx, ByteBuffer.wrap(smp.data), bi)
    }
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var audioStop = false
    /** Set when the microphone delivered nothing for [AUDIO_STALL_US]; the recording continues as video-only. */
    @Volatile private var audioAbandoned = false
    /** Video timestamp (µs) audio must reach before it may stop; set when recording finishes so the tail is not cut off. */
    @Volatile private var audioEndUs = Long.MAX_VALUE
    /** Reference clock reading ([SystemClock.elapsedRealtimeNanos]) taken when recording starts; every PTS is relative to it. */
    @Volatile private var startNanos = 0L
    private var w = 0
    private var h = 0
    private var lastPts = 0L
    private var out: AndroidStorageOutput? = null
    private val info = MediaCodec.BufferInfo()

    override fun start(width: Int, height: Int, fps: Int, output: StorageOutput) {
        val o = output as? AndroidStorageOutput ?: error("Unsupported output")
        out = o; w = width; h = height
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, maxOf(2_000_000, width * height * fps / 3))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        muxer = MediaMuxer(o.pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        startNanos = SystemClock.elapsedRealtimeNanos()
    }

    private fun nowUs() = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1000

    override fun captureTimeUs(): Long = if (startNanos == 0L) -1 else nowUs()

    private fun nextInput(c: MediaCodec): Int {
        repeat(500) {
            drain(false)
            val i = c.dequeueInputBuffer(10_000)
            if (i >= 0) return i
        }
        error("Video encoder stalled")
    }

    override fun addFrame(argb: IntArray, ptsUs: Long) {
        val c = codec ?: return
        val idx = nextInput(c)
        val img = c.getInputImage(idx) ?: error("No input image")
        fill(img, argb)
        val pts = maxOf(ptsUs, lastPts + 1) // strictly increasing, whatever the caller's clock does
        c.queueInputBuffer(idx, 0, w * h * 3 / 2, pts, 0)
        lastPts = pts
        drain(false)
        abandonAudioIfStalled()
    }

    /**
     * A microphone that opens but delivers no (more) data would hold the video back in the interleaver forever. After
     * [AUDIO_STALL_US] without an audio sample, drop the audio track, flush the queued video and carry on silently.
     */
    private fun abandonAudioIfStalled() {
        if (audioAbandoned || audioThread == null) return
        synchronized(lock) {
            if (!expectAudio) return
            if (!ordered.dropStalled(AUDIO, AUDIO_STALL_US)) return
            audioAbandoned = true; expectAudio = false
            DiagnosticLogger.w("Video", "Microphone delivered no audio for ${AUDIO_STALL_US / 1_000_000.0} s: continuing as video-only")
            startMuxerIfReady(force = true) // the video track may have been waiting for the audio format
            if (muxerStarted) ordered.pump()
        }
        audioStop = true; audioEndUs = 0
        runCatching { audioRecord?.stop() } // unblocks a read that never returns so the audio thread can exit
    }

    /** ARGB -> planar/semi-planar YUV 4:2:0 (BT.601 limited range) honouring the codec's row/pixel strides. */
    private fun fill(img: Image, argb: IntArray) {
        val py = img.planes[0]; val pu = img.planes[1]; val pv = img.planes[2]
        val yb = py.buffer; val ub = pu.buffer; val vb = pv.buffer
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = argb[y * w + x]
                val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
                yb.put(y * py.rowStride + x * py.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
                if ((y and 1) == 0 && (x and 1) == 0) {
                    val cu = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val cv = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    ub.put((y / 2) * pu.rowStride + (x / 2) * pu.pixelStride, cu.toByte())
                    vb.put((y / 2) * pv.rowStride + (x / 2) * pv.pixelStride, cv.toByte())
                }
            }
        }
    }

    private fun drain(eos: Boolean) {
        val c = codec ?: return
        val m = muxer ?: return
        var idle = 0
        while (true) {
            val i = c.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos || ++idle > 300) return else continue
            }
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) { track = m.addTrack(c.outputFormat); startMuxerIfReady() }
                continue
            }
            if (i < 0) continue
            val buf = c.getOutputBuffer(i)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && buf != null) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                queueSample(VIDEO, buf, info)
            }
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    override fun finish() {
        val c = codec ?: return
        try {
            // Audio keeps capturing until it reaches the last video timestamp so the final seconds are not cut short.
            audioEndUs = lastPts
            val idx = nextInput(c)
            c.queueInputBuffer(idx, 0, 0, lastPts + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            synchronized(lock) { ordered.end(VIDEO) }
            stopAudio()
            // Everything is encoded: write whatever the interleaver still holds, in timestamp order.
            synchronized(lock) { ordered.end(AUDIO); startMuxerIfReady(force = true); if (muxerStarted) ordered.pump() }
        } finally { release() }
    }

    // ---- microphone narration ---------------------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    override fun enableAudio(): Boolean {
        if (audioThread != null) return true
        if (codec == null) return false
        var rec: AudioRecord? = null
        var ac: MediaCodec? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) throw IllegalStateException("No microphone input available")
            // A generous ring buffer rides out short scheduling stalls without losing samples.
            rec = AudioRecord(MediaRecorder.AudioSource.MIC, AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 8, AUDIO_RATE))
            if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Microphone could not be opened")
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBuf)
            }
            ac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            ac.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            ac.start()
            audioRecord = rec; audioCodec = ac
            synchronized(lock) { expectAudio = true; ordered.activate(AUDIO) }
            val chunk = ByteArray(minBuf)
            audioThread = Thread({ audioLoop(rec, ac, chunk) }, "openir-audio").also { it.start() }
            DiagnosticLogger.i("Video", "Microphone narration enabled (AAC $AUDIO_RATE Hz mono)")
            return true
        } catch (t: Throwable) {
            DiagnosticLogger.w("Video", "Microphone narration unavailable: ${t.message}", t)
            runCatching { rec?.release() }; runCatching { ac?.release() }
            audioRecord = null; audioCodec = null
            return false
        }
    }

    private fun audioLoop(rec: AudioRecord, ac: MediaCodec, chunk: ByteArray) {
        val info = MediaCodec.BufferInfo()
        val timeline = AudioTimeline(AUDIO_RATE)
        val silence = ByteArray(chunk.size)
        try {
            rec.startRecording()
            var stopDeadlineNanos = 0L
            while (!audioAbandoned) {
                // Stop only once recording has finished AND the audio timeline has caught up with the last video frame
                // (bounded, so a dead microphone cannot hang the stop).
                if (audioStop) {
                    if (stopDeadlineNanos == 0L) stopDeadlineNanos = SystemClock.elapsedRealtimeNanos() + STOP_GRACE_NANOS
                    if (timeline.positionUs() >= audioEndUs || SystemClock.elapsedRealtimeNanos() > stopDeadlineNanos) break
                }
                val n = rec.read(chunk, 0, chunk.size)
                if (n < 0) throw IllegalStateException("AudioRecord read error $n")
                if (n < 2) continue
                val samples = n / 2
                val step = timeline.plan(samples, nowUs())
                // Lost / late data becomes silence so the timeline stays continuous; surplus samples are dropped.
                var gap = step.silence
                while (gap > 0) {
                    val part = minOf(gap, silence.size / 2)
                    feedAudio(ac, silence, part * 2, timeline.positionUs(), info)
                    timeline.advance(part); gap -= part
                    drainAudio(ac, info, false)
                }
                if (step.silence > 0 || step.drop > 0) DiagnosticLogger.w("Video", "Audio timeline corrected: +${step.silence} silent / -${step.drop} dropped samples")
                val keep = samples - step.drop
                if (keep > 0) {
                    feedAudio(ac, chunk, keep * 2, timeline.positionUs(), info, srcOffset = step.drop * 2)
                    timeline.advance(keep)
                }
                drainAudio(ac, info, false)
            }
            if (audioAbandoned) return
            runCatching { rec.stop() }
            feedAudio(ac, chunk, 0, timeline.positionUs(), info, eos = true)
            drainAudio(ac, info, true)
        } catch (t: Throwable) {
            if (audioAbandoned) return
            DiagnosticLogger.w("Video", "Microphone recording stopped, the video continues without further sound: ${t.message}", t)
            // The audio track will not deliver (more) data: stop waiting for it so video is still written.
            synchronized(lock) { ordered.end(AUDIO); if (audioTrack < 0) expectAudio = false; startMuxerIfReady(); if (muxerStarted) ordered.pump() }
        }
    }

    private fun feedAudio(ac: MediaCodec, data: ByteArray, len: Int, ptsUs: Long, info: MediaCodec.BufferInfo, eos: Boolean = false, srcOffset: Int = 0) {
        var off = 0
        var spins = 0
        while (true) {
            val idx = ac.dequeueInputBuffer(10_000)
            if (idx < 0) {
                drainAudio(ac, info, false)
                if (++spins > 500) throw IllegalStateException("Audio encoder stalled")
                continue
            }
            val ib = ac.getInputBuffer(idx) ?: throw IllegalStateException("No audio input buffer")
            ib.clear()
            val take = minOf(len - off, ib.remaining()) and 1.inv() // whole 16-bit samples
            if (take > 0) ib.put(data, srcOffset + off, take)
            val last = off + take >= len
            ac.queueInputBuffer(idx, 0, take, ptsUs + (off / 2) * 1_000_000L / AUDIO_RATE, if (eos && last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            off += take
            if (last) return
        }
    }

    private fun drainAudio(ac: MediaCodec, info: MediaCodec.BufferInfo, eos: Boolean) {
        var idle = 0
        while (true) {
            val i = ac.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!eos || ++idle > 300) return else continue }
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) { muxer?.let { audioTrack = it.addTrack(ac.outputFormat); startMuxerIfReady() } }
                continue
            }
            if (i < 0) continue
            val buf = ac.getOutputBuffer(i)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && buf != null) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                queueSample(AUDIO, buf, info)
            }
            ac.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private fun stopAudio() {
        audioStop = true
        audioThread?.let { runCatching { it.join(STOP_GRACE_NANOS / 1_000_000 + 2_000) } }
        audioThread = null
        // If the audio track never arrived, stop waiting for it so the already-encoded video is still written.
        synchronized(lock) { if (expectAudio && audioTrack < 0) { expectAudio = false; ordered.end(AUDIO) } }
    }

    /** Starts the muxer once the video track (and the audio track, when narration is on) is known, then writes queued samples. Hold [lock]. */
    private fun startMuxerIfReady(force: Boolean = false) {
        val m = muxer ?: return
        if (muxerStarted || track < 0 || (expectAudio && audioTrack < 0 && !force)) return
        m.start(); muxerStarted = true
        ordered.pump()
    }

    /** Copies an encoded sample into the interleaver, which releases samples to the muxer in non-decreasing timestamp order. */
    private fun queueSample(trackId: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val copy = ByteArray(info.size); buf.get(copy)
        synchronized(lock) {
            if (muxer == null) return
            ordered.offer(trackId, info.presentationTimeUs, Sample(copy, info.flags))
            if (muxerStarted) ordered.pump()
        }
    }

    override fun abort() = release()

    private fun release() {
        audioEndUs = 0 // aborting (or already finished): do not wait for audio to catch up
        stopAudio()
        runCatching { audioRecord?.stop() }; runCatching { audioRecord?.release() }; audioRecord = null
        runCatching { audioCodec?.stop() }; runCatching { audioCodec?.release() }; audioCodec = null
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
        synchronized(lock) {
            runCatching { if (muxerStarted) muxer?.stop() }; runCatching { muxer?.release() }; muxer = null
            muxerStarted = false
        }
    }

    private companion object {
        const val AUDIO_RATE = 44_100
        /** No audio sample for this long (from start, or mid-recording) => the microphone is treated as dead. */
        const val AUDIO_STALL_US = 2_500_000L
        const val VIDEO = 0
        const val AUDIO = 1
        /** Longest the audio thread may keep recording after stop to catch up with the final video frame. */
        const val STOP_GRACE_NANOS = 3_000_000_000L
    }
}
