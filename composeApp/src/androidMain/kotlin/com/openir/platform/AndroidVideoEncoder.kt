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
import com.openir.diag.DiagnosticLogger
import java.nio.ByteBuffer

/**
 * Hardware-accelerated H.264 (MediaCodec) into an MP4 (MediaMuxer) written straight to the chosen storage file descriptor.
 * Optionally muxes microphone narration (AudioRecord -> AAC-LC) as a second track. Audio is aligned to the video clock: its
 * timestamps are measured from the moment the first video frame was captured, and PCM captured before that is discarded.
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
    private class Sample(val track: Int, val data: ByteArray, val flags: Int, val ptsUs: Long)
    private val pendingSamples = ArrayList<Sample>()
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var audioStop = false
    @Volatile private var firstFrameNanos = 0L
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
    }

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
        c.queueInputBuffer(idx, 0, w * h * 3 / 2, ptsUs, 0)
        lastPts = ptsUs
        drain(false)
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
                writeSample(track, buf, info)
            }
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    override fun finish() {
        val c = codec ?: return
        try {
            val idx = nextInput(c)
            c.queueInputBuffer(idx, 0, 0, lastPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            stopAudio()
        } finally { release() }
    }

    // ---- microphone narration ---------------------------------------------------------------------------------------

    override fun onFirstFrameCaptured() { firstFrameNanos = System.nanoTime() }

    @SuppressLint("MissingPermission")
    override fun enableAudio(): Boolean {
        if (audioThread != null || codec == null) return audioThread != null
        var rec: AudioRecord? = null
        var ac: MediaCodec? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) throw IllegalStateException("No microphone input available")
            rec = AudioRecord(MediaRecorder.AudioSource.MIC, AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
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
            synchronized(lock) { expectAudio = true }
            val chunk = ByteArray(minBuf)
            audioThread = Thread({ audioLoop(rec, ac, chunk) }, "openir-audio").also { it.start() }
            DiagnosticLogger.i("Video", "Microphone narration enabled (AAC ${AUDIO_RATE} Hz mono)")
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
        var samples = 0L
        var basePts = -1L
        try {
            rec.startRecording()
            while (!audioStop) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n < 0) throw IllegalStateException("AudioRecord read error $n")
                val t0 = firstFrameNanos
                if (n == 0 || t0 == 0L) continue // nothing yet, or before video PTS 0: discard so tracks start together
                if (basePts < 0) basePts = ((System.nanoTime() - t0) / 1000 - (n / 2) * 1_000_000L / AUDIO_RATE).coerceAtLeast(0)
                feedAudio(ac, chunk, n, basePts + samples * 1_000_000 / AUDIO_RATE, info)
                samples += n / 2
                drainAudio(ac, info, false)
            }
            feedAudio(ac, chunk, 0, basePts.coerceAtLeast(0) + samples * 1_000_000 / AUDIO_RATE, info, eos = true)
            drainAudio(ac, info, true)
        } catch (t: Throwable) {
            DiagnosticLogger.w("Video", "Microphone recording stopped, the video continues without further sound: ${t.message}", t)
            // If the audio track never reached the muxer, stop waiting for it so the video can still be written.
            synchronized(lock) { if (audioTrack < 0) { expectAudio = false; startMuxerIfReady() } }
        }
    }

    private fun feedAudio(ac: MediaCodec, data: ByteArray, len: Int, ptsUs: Long, info: MediaCodec.BufferInfo, eos: Boolean = false) {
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
            val take = minOf(len - off, ib.remaining())
            if (take > 0) ib.put(data, off, take)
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
            if (info.size > 0 && buf != null && audioTrack >= 0) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                writeSample(audioTrack, buf, info)
            }
            ac.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private fun stopAudio() {
        audioStop = true
        audioThread?.let { runCatching { it.join(3_000) } }
        audioThread = null
        // If the audio track never arrived, stop waiting for it so the already-encoded video is still written.
        synchronized(lock) { if (expectAudio && audioTrack < 0) { expectAudio = false; startMuxerIfReady() } }
    }

    /** Starts the muxer once the video track (and the audio track, when narration is on) is known, then flushes early samples. Hold [lock]. */
    private fun startMuxerIfReady() {
        val m = muxer ?: return
        if (muxerStarted || track < 0 || (expectAudio && audioTrack < 0)) return
        m.start(); muxerStarted = true
        for (p in pendingSamples) {
            val bi = MediaCodec.BufferInfo().apply { set(0, p.data.size, p.ptsUs, p.flags) }
            m.writeSampleData(p.track, ByteBuffer.wrap(p.data), bi)
        }
        pendingSamples.clear()
    }

    private fun writeSample(trackIndex: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            val m = muxer ?: return
            if (muxerStarted) m.writeSampleData(trackIndex, buf, info)
            else {
                val copy = ByteArray(info.size); buf.get(copy)
                pendingSamples.add(Sample(trackIndex, copy, info.flags, info.presentationTimeUs))
            }
        }
    }

    override fun abort() = release()

    private fun release() {
        stopAudio()
        runCatching { audioRecord?.stop() }; runCatching { audioRecord?.release() }; audioRecord = null
        runCatching { audioCodec?.stop() }; runCatching { audioCodec?.release() }; audioCodec = null
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
        synchronized(lock) {
            runCatching { if (muxerStarted) muxer?.stop() }; runCatching { muxer?.release() }; muxer = null
            muxerStarted = false; pendingSamples.clear()
        }
    }

    private companion object { const val AUDIO_RATE = 44_100 }
}
