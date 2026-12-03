package com.openirstudio.platform

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer

/** Hardware-accelerated H.264 (MediaCodec) into an MP4 (MediaMuxer) written straight to the chosen storage file descriptor. */
class AndroidVideoEncoder : VideoEncoder {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var muxerStarted = false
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
                track = m.addTrack(c.outputFormat); m.start(); muxerStarted = true
                continue
            }
            if (i < 0) continue
            val buf = c.getOutputBuffer(i)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && muxerStarted && buf != null) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                m.writeSampleData(track, buf, info)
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
        } finally { release() }
    }

    override fun abort() = release()

    private fun release() {
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
        runCatching { if (muxerStarted) muxer?.stop() }; runCatching { muxer?.release() }; muxer = null
        muxerStarted = false
    }
}
