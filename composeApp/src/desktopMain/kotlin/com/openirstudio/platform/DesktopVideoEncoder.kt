package com.openirstudio.platform

import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameRecorder
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.image.BufferedImage

/** H.264 / MP4 via JavaCV (FFmpeg) on Windows and Linux. Writes straight to the chosen file path. */
class DesktopVideoEncoder : VideoEncoder {
    private var rec: FFmpegFrameRecorder? = null
    private var image: BufferedImage? = null
    private val converter = Java2DFrameConverter()
    private var w = 0
    private var h = 0

    override fun start(width: Int, height: Int, fps: Int, output: StorageOutput) {
        val path = output.filePath ?: error("Video output must be a file path")
        w = width; h = height
        image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val r = FFmpegFrameRecorder(path, width, height, 0)
        r.format = "mp4"
        r.videoCodec = avcodec.AV_CODEC_ID_H264
        r.pixelFormat = avutil.AV_PIX_FMT_YUV420P
        r.frameRate = fps.toDouble()
        r.videoBitrate = maxOf(2_000_000, width * height * fps / 3)
        r.setVideoOption("preset", "veryfast")
        r.start()
        rec = r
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
}
