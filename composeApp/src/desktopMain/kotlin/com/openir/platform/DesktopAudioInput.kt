package com.openir.platform

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * Microphone as seen by [DesktopVideoEncoder]: 44.1 kHz, 16-bit, mono, little-endian PCM. A seam so the narration path can be
 * tested without audio hardware. All methods except [open] must tolerate being called from a different thread than [read]
 * ([stop] / [close] are how a stuck capture is torn down).
 */
interface DesktopAudioInput {
    /** Opens the default input device. False (or an exception) means no microphone: the recording stays silent. */
    fun open(): Boolean
    fun start()
    /** Bytes ready to read without blocking. */
    fun available(): Int
    fun read(buf: ByteArray, off: Int, len: Int): Int
    fun stop()
    fun close()
}

/** The system's default input device through Java Sound (WASAPI/DirectSound on Windows, ALSA/PulseAudio on Linux). */
class JavaSoundInput : DesktopAudioInput {
    private var line: TargetDataLine? = null

    override fun open(): Boolean {
        val info = DataLine.Info(TargetDataLine::class.java, FORMAT)
        if (!AudioSystem.isLineSupported(info)) return false
        val l = AudioSystem.getLine(info) as TargetDataLine
        l.open(FORMAT, RING_BYTES) // ~2 s ring buffer rides out scheduling stalls
        line = l
        return true
    }
    override fun start() { line?.start() }
    override fun available() = line?.available() ?: 0
    override fun read(buf: ByteArray, off: Int, len: Int) = line?.read(buf, off, len) ?: -1
    override fun stop() { runCatching { line?.stop() } }
    override fun close() { runCatching { line?.stop() }; runCatching { line?.close() }; line = null }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val RING_BYTES = SAMPLE_RATE * 2 * 2
        private val FORMAT = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, false)

        /** True when the OS exposes a default capture line. Desktop has no permission prompt, so this is the whole check. */
        fun available(): Boolean = runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, FORMAT)) }.getOrDefault(false)
    }
}

/** Desktop has no runtime microphone prompt: "granted" simply means a default input device exists. */
class DesktopMicrophoneAccess : MicrophoneAccess {
    override fun isGranted() = JavaSoundInput.available()
    override suspend fun request() = isGranted()
}
