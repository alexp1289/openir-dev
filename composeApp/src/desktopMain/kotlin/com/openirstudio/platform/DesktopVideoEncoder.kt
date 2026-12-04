package com.openirstudio.platform

import com.openirstudio.diag.DiagnosticLogger
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameRecorder
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.image.BufferedImage

/**
 * MP4 via JavaCV (LGPL-only FFmpeg build) on Windows and Linux. Writes straight to the chosen file path.
 * Encodes H.264 with `libopenh264` (BSD-2-Clause) at a high bitrate; the GPL-licensed `libx264` is not used or
 * shipped. If `libopenh264` is unavailable in the FFmpeg build on this platform, falls back to high-quality MJPEG.
 */
class DesktopVideoEncoder : VideoEncoder {
    private var rec: FFmpegFrameRecorder? = null
    private var image: BufferedImage? = null
    private val converter = Java2DFrameConverter()
    private var w = 0
    private var h = 0

    /** Codec actually in use ("libopenh264" or "mjpeg"); exposed for diagnostics/tests. */
    var activeCodec: String = ""
        private set

    override fun start(width: Int, height: Int, fps: Int, output: StorageOutput) {
        val path = output.filePath ?: error("Video output must be a file path")
        w = width; h = height
        image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val h264 = runCatching { open(path, width, height, fps, openH264 = true) }
        val r = h264.getOrNull() ?: run {
            DiagnosticLogger.w("Video", "libopenh264 unavailable (${h264.exceptionOrNull()?.message}); falling back to MJPEG")
            open(path, width, height, fps, openH264 = false)
        }
        activeCodec = if (r.videoCodecName == "libopenh264") "libopenh264" else "mjpeg"
        rec = r
    }

    private fun open(path: String, width: Int, height: Int, fps: Int, openH264: Boolean): FFmpegFrameRecorder {
        val r = FFmpegFrameRecorder(path, width, height, 0)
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
        try { r.start() } catch (t: Throwable) { runCatching { r.release() }; throw t }
        return r
    }

    override fun addFrame(argb: IntArray, ptsUs: Long) {
        val r = rec ?: return
        val img = image ?: return
        img.setRGB(0, 0, w, h, argb, 0, w)
        r.timestamp = ptsUs
        r.record(converter.convert(img))
    }

    override fun finish() { rec?.let { runCatching { it.stop() }; runCatching { it.release() } }; rec = null }
    override fun abort() = finish()

    private companion object {
        const val H264_BITRATE = 6_000_000
        const val MJPEG_QSCALE = 2.0
    }
}
