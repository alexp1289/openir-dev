package com.openirstudio.device.thermalmaster

import com.openirstudio.diag.LogLevel
import com.openirstudio.diag.LogMeta
import com.openirstudio.diag.OpenIrLogger
import com.openirstudio.device.*
import com.openirstudio.device.thermalmaster.ThermalMasterProtocol as P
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
    /** Armed after open() and setGain(): the next valid frame logs its markers + metadata rows once. */
    private var dumpNextFrame = true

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
        info("Handshake 1/7: claim control + stream interfaces")
        if (!connection.claimInterface(P.INTERFACE_CONTROL) || !connection.claimInterface(P.INTERFACE_STREAM)) {
            throw UsbIoException("Could not claim camera interfaces")
        }
        info("Handshake 2/7: identify (read model register)")
        modelRegister = printable(read(P.readRegister(P.REG_MODEL, 30), 30)) // identify (also wakes the command channel)
        info("Handshake 3/7: initial start-stream command")
        read(P.startStream(), 1)                        // initial start
        delay(P.DELAY_BEFORE_STREAM_IFACE_MS)
        info("Handshake 4/7: activate stream interface (alt ${P.ALT_STREAM_ACTIVE})")
        if (!connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_ACTIVE)) warn("Stream alternate setting was rejected")
        info("Handshake 5/7: start-stream interface request")
        connection.controlTransfer(P.REQ_TYPE_OUT_DEVICE, P.REQ_START_STREAM_INTERFACE, 0, P.START_STREAM_INDEX, null, 0, 1000)
        delay(P.DELAY_CAMERA_READY_MS)
        info("Handshake 6/7: flush stream endpoint")
        connection.bulkRead(P.ENDPOINT_VIDEO_IN, chunk, P.BULK_CHUNK, 100) // expected to time out / flush
        info("Handshake 7/7: final start-stream command")
        read(P.startStream(), 1)                        // final start
        dumpNextFrame = true
        info("Handshake complete")
    }

    override suspend fun readFrame(): ThermalFrame? {
        var pos = 0
        var resynced = false
        while (pos < total) {
            val n = connection.bulkRead(P.ENDPOINT_VIDEO_IN, chunk, P.BULK_CHUNK, 1000)
            if (n == UsbConnection.TIMEOUT) {
                OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.timeout", "Bulk read timed out ($consecutiveTimeouts in a row)", meta(P.ENDPOINT_VIDEO_IN))
                if (++consecutiveTimeouts >= 5) { OpenIrLogger.e(TAG, "Camera stopped sending frames", meta(P.ENDPOINT_VIDEO_IN)); throw UsbIoException("Camera stopped sending frames") }
                continue
            }
            if (n < 0) { OpenIrLogger.e(TAG, "USB read error $n", meta(P.ENDPOINT_VIDEO_IN)); throw UsbIoException("USB read error $n") }
            consecutiveTimeouts = 0
            if (n == 0) continue
            val end = pos + n
            // A frame ends with a short 12-byte transfer. Anything inconsistent (e.g. the partial duplicate
            // emitted right after a shutter click) is discarded and we re-synchronise on the next frame.
            if ((n == P.MARKER_SIZE && end < total) || (end >= total && n != P.MARKER_SIZE) || end > total) {
                OpenIrLogger.throttled(LogLevel.DEBUG, TAG, "$TAG.resync", "Malformed / partial packet ($n bytes at $pos); resynchronising", meta(P.ENDPOINT_VIDEO_IN))
                pos = 0; resynced = true; continue
            }
            chunk.copyInto(frameBuf, pos, 0, n)
            pos = end
        }
        if (le32(frameBuf, P.CNT1_OFFSET) != le32(frameBuf, total - P.MARKER_SIZE + P.CNT1_OFFSET)) {
            OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.counter", "Frame start / end counters differ; frame dropped", meta(P.ENDPOINT_VIDEO_IN))
            return null
        }
        if (resynced) return null // first complete frame after a shutter resync is dropped to stay glitch-free
        if (dumpNextFrame) { dumpNextFrame = false; logHeaderDump() }
        val raw = IntArray(w * h)
        val base = P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h)
        for (i in raw.indices) raw[i] = (frameBuf[base + 2 * i].toInt() and 0xFF) or ((frameBuf[base + 2 * i + 1].toInt() and 0xFF) shl 8)
        return ThermalFrame(profile, gain, raw, serial++)
    }

    /** One-shot diagnostic: start marker, metadata rows (h..h+1) and end marker as hex, to verify gain telemetry. No pixel data. */
    private fun logHeaderDump() {
        fun hex(from: Int, len: Int) = (from until from + len).joinToString(" ") { "%02x".format(frameBuf[it].toInt() and 0xFF) }
        val metaStart = P.MARKER_SIZE + 2 * h * w
        val rowBytes = 2 * w
        val msg = "Frame dump (gain=$gain, serial=$serial): start=[${hex(0, P.MARKER_SIZE)}] " +
            "row$h=[${hex(metaStart, rowBytes)}] row${h + 1}=[${hex(metaStart + rowBytes, rowBytes)}] " +
            "end=[${hex(total - P.MARKER_SIZE, P.MARKER_SIZE)}]"
        OpenIrLogger.i(TAG, msg, meta())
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

    override suspend fun setGain(gain: GainMode) { send(P.setGain(gain == GainMode.HIGH)); this.gain = gain; dumpNextFrame = true; info("Gain set to $gain") }
    override suspend fun triggerShutter() { send(P.shutter()); info("NUC shutter command sent") }

    override fun close() {
        info("Driver closing (stream interface to idle)")
        runCatching { connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_IDLE) }
        runCatching { connection.close() }
    }

    /** Lifecycle, protocol errors and throttled frame anomalies go through [OpenIrLogger] tagged with this driver's id. */
    private fun meta(endpoint: Int? = null) = LogMeta.of(vidPid = LogMeta.vidPid(profile.vendorId, profile.productId), frameSerial = serial, gainMode = gain.name, usbEndpoint = endpoint?.let { "0x" + it.toString(16) })
    private fun info(m: String) = OpenIrLogger.i(TAG, m, meta())
    private fun warn(m: String) = OpenIrLogger.w(TAG, m, meta())

    companion object { private const val TAG = "thermalmaster" }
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
