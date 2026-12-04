package com.openirstudio.device

import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.protocol.ThermalMasterProtocol as P
import kotlinx.coroutines.delay

/** Driver for Thermal Master P3 / P1. All vendor-specific protocol handling lives here. */
class ThermalMasterDriver(
    private val connection: UsbConnection,
    override val profile: CameraDeviceProfile,
) : ThermalCameraDriver {
    private val w = profile.width
    private val h = profile.height
    private val payload = P.frameBytes(w, h)
    private val total = payload + 2 * P.MARKER_SIZE          // start marker + pixels + end marker
    private val frameBuf = ByteArray(total)
    private val chunk = ByteArray(P.BULK_CHUNK)
    private var gain = GainMode.HIGH
    private var serial = 0L
    private var consecutiveTimeouts = 0
    private var modelRegister: String? = null

    // ---- command / status / response helpers (control transfers share one state machine; keep serial) ----
    private fun send(cmd: ByteArray) {
        check(connection.controlTransfer(P.REQ_TYPE_OUT_INTERFACE, P.REQ_SEND_COMMAND, 0, P.INTERFACE_CONTROL, cmd, cmd.size, 1000) >= 0) { "command write failed" }
        status()
    }
    private fun status() { connection.controlTransfer(P.REQ_TYPE_IN_INTERFACE, P.REQ_READ_STATUS, 0, P.INTERFACE_CONTROL, ByteArray(1), 1, 1000) }
    private fun read(cmd: ByteArray, length: Int): ByteArray {
        send(cmd)
        val out = ByteArray(length)
        connection.controlTransfer(P.REQ_TYPE_IN_INTERFACE, P.REQ_READ_RESPONSE, 0, P.INTERFACE_CONTROL, out, length, 1000)
        status()
        return out
    }

    override suspend fun open() {
        DiagnosticLogger.i(TAG, "Handshake 1/7: claim control + stream interfaces")
        if (!connection.claimInterface(P.INTERFACE_CONTROL) || !connection.claimInterface(P.INTERFACE_STREAM)) {
            throw UsbIoException("Could not claim camera interfaces")
        }
        DiagnosticLogger.i(TAG, "Handshake 2/7: identify (read model register)")
        modelRegister = printable(read(P.readRegister(P.REG_MODEL, 30), 30)) // identify (also wakes the command channel)
        DiagnosticLogger.i(TAG, "Handshake 3/7: initial start-stream command")
        read(P.startStream(), 1)                        // initial start
        delay(P.DELAY_BEFORE_STREAM_IFACE_MS)
        DiagnosticLogger.i(TAG, "Handshake 4/7: activate stream interface (alt ${P.ALT_STREAM_ACTIVE})")
        if (!connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_ACTIVE)) DiagnosticLogger.w(TAG, "Stream alternate setting was rejected")
        DiagnosticLogger.i(TAG, "Handshake 5/7: start-stream interface request")
        connection.controlTransfer(P.REQ_TYPE_OUT_DEVICE, P.REQ_START_STREAM_INTERFACE, 0, P.START_STREAM_INDEX, null, 0, 1000)
        delay(P.DELAY_CAMERA_READY_MS)
        DiagnosticLogger.i(TAG, "Handshake 6/7: flush stream endpoint")
        connection.bulkRead(P.ENDPOINT_VIDEO_IN, chunk, P.BULK_CHUNK, 100) // expected to time out / flush
        DiagnosticLogger.i(TAG, "Handshake 7/7: final start-stream command")
        read(P.startStream(), 1)                        // final start
        DiagnosticLogger.i(TAG, "Handshake complete")
    }

    override suspend fun readFrame(): ThermalFrame? {
        var pos = 0
        var resynced = false
        while (pos < total) {
            val n = connection.bulkRead(P.ENDPOINT_VIDEO_IN, chunk, P.BULK_CHUNK, 1000)
            if (n == UsbConnection.TIMEOUT) {
                if (++consecutiveTimeouts >= 5) throw UsbIoException("Camera stopped sending frames")
                continue
            }
            if (n < 0) throw UsbIoException("USB read error $n")
            consecutiveTimeouts = 0
            if (n == 0) continue
            val end = pos + n
            // A frame ends with a short 12-byte transfer. Anything inconsistent (e.g. the partial duplicate
            // emitted right after a shutter click) is discarded and we re-synchronise on the next frame.
            if ((n == P.MARKER_SIZE && end < total) || (end >= total && n != P.MARKER_SIZE) || end > total) {
                pos = 0; resynced = true; continue
            }
            chunk.copyInto(frameBuf, pos, 0, n)
            pos = end
        }
        if (le32(frameBuf, P.CNT1_OFFSET) != le32(frameBuf, total - P.MARKER_SIZE + P.CNT1_OFFSET)) return null
        if (resynced) return null // first complete frame after a shutter resync is dropped to stay glitch-free
        val raw = IntArray(w * h)
        val base = P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h)
        for (i in raw.indices) raw[i] = (frameBuf[base + 2 * i].toInt() and 0xFF) or ((frameBuf[base + 2 * i + 1].toInt() and 0xFF) shl 8)
        return ThermalFrame(profile, gain, raw, serial++)
    }

    /** ASCII text if the register looks like a string, otherwise null (never shows binary noise to the user). */
    private fun printable(b: ByteArray): String? {
        val text = b.takeWhile { it.toInt() != 0 }.map { it.toInt() and 0xFF }
        return if (text.size >= 2 && text.all { it in 0x20..0x7E }) text.joinToString("") { it.toChar().toString() }.trim().ifEmpty { null } else null
    }

    override fun describe(state: CameraConnectionState) = ConnectedCameraDetails.from(
        profile, state, extras = listOfNotNull(modelRegister?.let { "Model register" to it }),
    )

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    override suspend fun setGain(gain: GainMode) { send(P.setGain(gain == GainMode.HIGH)); this.gain = gain; DiagnosticLogger.i(TAG, "Gain set to $gain") }
    override suspend fun triggerShutter() { send(P.shutter()); DiagnosticLogger.i(TAG, "NUC shutter command sent") }

    override fun close() {
        DiagnosticLogger.i(TAG, "Driver closing (stream interface to idle)")
        runCatching { connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_IDLE) }
        runCatching { connection.close() }
    }

    companion object { private const val TAG = "Driver" }
}

/** Thermal Master camera models (VID/PID, native geometry and factory radiometry); all protocol facts come from [P]. */
object ThermalMasterProfiles {
    private fun profile(id: String, name: String, pid: Int, w: Int, h: Int) = CameraDeviceProfile(
        id = id, displayName = name, manufacturer = "Thermal Master",
        driverName = "Thermal Master driver", protocolName = "Raw radiometric USB stream (vendor control + bulk)",
        vendorId = P.VENDOR_ID, productId = pid, width = w, height = h, nativeFps = P.NATIVE_FPS,
        gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities(manualShutter = true, gainSwitching = true), isSimulated = false,
        autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
        highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        factoryRawToCelsius = { raw, _ -> P.rawToCelsius(raw) },
    )
    val P3 = profile("thermalmaster-p3", "Thermal Master P3", P.PRODUCT_ID_P3, 256, 192)
    val P1 = profile("thermalmaster-p1", "Thermal Master P1", P.PRODUCT_ID_P1, 160, 120)
}

object ThermalMasterDriverFactory : ThermalCameraDriverFactory {
    override val id = "thermalmaster"
    override val profiles = listOf(ThermalMasterProfiles.P3, ThermalMasterProfiles.P1)
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver = ThermalMasterDriver(connection, profile)
}
