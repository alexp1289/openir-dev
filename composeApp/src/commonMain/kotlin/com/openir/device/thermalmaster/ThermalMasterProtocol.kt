package com.openir.device.thermalmaster

/**
 * Clean-room protocol constants for the Thermal Master P3 / P1 USB thermal cameras.
 *
 * Only functional facts (IDs, request codes, byte offsets, unit conversions) were extracted from
 * publicly documented captures; all code in this project is original. Reference clones live in
 * `_reference/` which is git-ignored and never committed.
 */
object ThermalMasterProtocol {
    const val VENDOR_ID = 0x3474

    // Interfaces: 0 = control/commands, 1 = video (alt 0 idle, alt 1 streaming)
    const val INTERFACE_CONTROL = 0
    const val INTERFACE_STREAM = 1
    const val ALT_STREAM_IDLE = 0
    const val ALT_STREAM_ACTIVE = 1
    const val ENDPOINT_VIDEO_IN = 0x81

    // Vendor control transfers
    const val REQ_TYPE_OUT_INTERFACE = 0x41
    const val REQ_TYPE_IN_INTERFACE = 0xC1
    const val REQ_TYPE_OUT_DEVICE = 0x40
    const val REQ_SEND_COMMAND = 0x20
    const val REQ_READ_RESPONSE = 0x21
    const val REQ_READ_STATUS = 0x22
    const val REQ_START_STREAM_INTERFACE = 0xEE
    const val START_STREAM_INDEX = 1

    const val COMMAND_SIZE = 18

    // Command types (first two bytes, big-endian on the wire), params, registers
    const val CMD_READ_REGISTER = 0x0101
    /** Gain command group: [PARAM_READ] reads the current gain (1 = high, 0 = low), [PARAM_GAIN] sets it. */
    const val CMD_GAIN = 0x012F
    const val CMD_SHUTTER = 0x0136
    const val PARAM_READ = 0x0081
    const val PARAM_GAIN = 0x0041
    const val PARAM_SHUTTER = 0x0043
    const val CMD_SYSTEM = 0x1010
    const val CMD_REALTIME = 0x010F
    const val CMD_FFC = 0x1002
    const val PARAM_DEVICE_TEMP = 0x0091
    const val PARAM_VTEMP_KN = 0x0094
    const val VTEMP_KN_SCALE = 10_000.0
    const val PARAM_REALTIME = 0x0086
    const val PARAM_SHUTTER_STATE = 0x0083

    // Device-information registers (read with CMD_READ_REGISTER; response length differs per register)
    const val REG_CHIP_ID = 0x01              // 30 bytes, text
    const val REG_FIRMWARE_COMPILE_DATE = 0x02 // 12 bytes, text; reads like a revision ("00.00.02.17") on a real P3
    const val REG_FIRMWARE_VERSION = 0x06     // 64 bytes, text, e.g. "P30-1A00800061" on a real P3
    const val REG_SERIAL_STRING = 0x07        // 64 bytes, text: model + serial, e.g. "P3025043EG090900549" (same as the USB iSerialNumber)
    const val REG_BINARY_TABLE_A = 0x08       // 64 bytes of binary data on a real P3 (not text)
    const val REG_BINARY_TABLE_B = 0x09       // 64 bytes of binary data on a real P3 (not text)
    const val LEN_CHIP_ID = 30
    const val LEN_FIRMWARE_COMPILE_DATE = 12
    const val LEN_IDENTITY_TEXT = 64

    // Realtime-status selector (argument of CMD_REALTIME / PARAM_REALTIME)
    const val REALTIME_SENSOR_VTEMP = 0
    /** Not used: the vendor library has no FPC read ("this command is currently unsupported"); a P3 answers it with the VTEMP value. */
    const val REALTIME_FPC_TEMP = 1

    // Read-only status reads (diagnostics only; nothing here changes camera state)
    /** Device mode read: [PARAM_DEVICE_MODE] on [CMD_READ_REGISTER] answers one byte, see [deviceModeName]. */
    const val PARAM_DEVICE_MODE = 0x0082
    /** Auto-FFC enable read: [CMD_FFC] / [PARAM_AUTO_FFC_STATUS], one byte (0 = disabled, 1 = enabled). */
    const val PARAM_AUTO_FFC_STATUS = 0x0081
    /** Auto-FFC parameter read: [CMD_FFC] / [PARAM_AUTO_FFC_PARAM], register low byte = parameter index, high byte = [AUTO_FFC_VALUE] or [AUTO_FFC_LIMITS]. */
    const val PARAM_AUTO_FFC_PARAM = 0x0082
    const val AUTO_FFC_VALUE = 1
    const val AUTO_FFC_LIMITS = 2
    const val AUTO_FFC_PARAM_THRESHOLD = 0
    const val AUTO_FFC_PARAM_MIN_INTERVAL = 1
    const val AUTO_FFC_PARAM_MAX_INTERVAL = 2
    /** Length requested for an auto-FFC parameter answer; the unit and exact layout are not confirmed, so the raw bytes are kept. */
    const val LEN_AUTO_FFC_PARAM = 4

    fun deviceModeName(raw: Int?): String = when (raw) {
        0 -> "startup"; 1 -> "preview"; 2 -> "video out"; 3 -> "update (do not stream)"; 4 -> "device error"
        null -> "unreadable"; else -> "unknown ($raw)"
    }

    // Shutter state byte returned by CMD_FFC / PARAM_SHUTTER_STATE
    const val SHUTTER_CLOSED = 0
    const val SHUTTER_OPEN = 1

    // Command status byte (control request 0xC1 / REQ_READ_STATUS), read as the whole byte. Confirmed from the vendor library's own
    // check and from a real P3: 1 = busy (poll again after 1 ms), 2 and 3 = success. A read command reports 2 ("answer ready")
    // after it was sent and 3 once the answer was fetched; a write reports 3. Anything else (0, 0xFF) = the command was not accepted.
    const val STATUS_BUSY = 1
    const val STATUS_DATA_READY = 2
    const val STATUS_COMPLETE = 3
    const val STATUS_RETRY_DELAY_MS = 1L
    const val STATUS_MAX_BUSY_POLLS = 200

    /** A telemetry field the camera did not confirm this many times in a row is dropped from polling for the session. */
    const val TELEMETRY_MAX_FAILURES = 3

    /**
     * Measured on a real P3 (P30-1A00800061): after a gain command its control endpoint is silent for about 3-4 s while it recalibrates.
     * A read-back at +0.8 s got status 4 then timeouts, and telemetry sent at +4 s / +7 s timed out until the camera dropped off the bus.
     */
    const val GAIN_QUIET_MS = 4_000L

    /** Device temperature register is reported in hundredths of a degree. */
    const val DEVICE_TEMP_DIVISOR = 100.0

    // Delays mandated by the camera start sequence (without them it accepts commands but never streams)
    const val DELAY_BEFORE_STREAM_IFACE_MS = 1_000L
    const val DELAY_CAMERA_READY_MS = 2_000L

    // Frame transport
    const val MARKER_SIZE = 12
    const val BULK_CHUNK = 16_384
    const val NATIVE_FPS = 25
    const val AUTO_NUC_INTERVAL_SECONDS = 90
    /** Nominal mechanical shutter (NUC) cycle. Only the fallback hold when the camera's own shutter state cannot be read. */
    const val NUC_HOLD_MS = 500L
    /** Safety net: a hardware-driven hold never lasts longer than this, whatever the camera reports. */
    const val NUC_HOLD_TIMEOUT_MS = 2_000L
    /** Shutter state is polled this often while the info-line counter stands still (diagnostics, read-only). */
    const val STALL_SHUTTER_POLL_MS = 100L
    /** Shutter state is polled at most this often while a hold is active. */
    const val NUC_POLL_INTERVAL_MS = 40L

    // Marker sync bytes (byte 1 of a 12-byte marker); counters are little-endian
    const val SYNC_START_EVEN = 0x8C
    const val SYNC_START_ODD = 0x8D
    const val SYNC_END_EVEN = 0x8E
    const val SYNC_END_ODD = 0x8F
    const val CNT1_OFFSET = 2
    const val CNT3_OFFSET = 10
    const val CNT3_INCREMENT = 40
    const val CNT3_WRAP = 2048

    // Radiometry: 16-bit raw is 1/64 kelvin
    const val RAW_UNITS_PER_KELVIN = 64.0
    const val KELVIN_OFFSET = 273.15
    const val HIGH_GAIN_MIN_C = -20.0
    const val HIGH_GAIN_MAX_C = 150.0
    const val LOW_GAIN_MIN_C = 0.0
    const val LOW_GAIN_MAX_C = 550.0

    fun rawToCelsius(raw: Int): Double = raw / RAW_UNITS_PER_KELVIN - KELVIN_OFFSET
    fun celsiusToRaw(c: Double): Int = ((c + KELVIN_OFFSET) * RAW_UNITS_PER_KELVIN).toInt()

    /** Total rows in a frame buffer: IR image + 2 metadata rows + thermal matrix. */
    fun rows(sensorHeight: Int) = 2 * sensorHeight + 2

    /** Frame payload bytes: P3 (256x192) = 197,632; P1 (160x120) = 77,440. */
    fun frameBytes(w: Int, h: Int) = 2 * rows(h) * w

    /** Word (16-bit) index of the first thermal pixel: rows 0..h-1 IR, h..h+1 metadata, h+2.. thermal. */
    fun thermalWordOffset(w: Int, h: Int) = (h + 2) * w

    /** CRC16-CCITT (poly 0x1021, init 0). The camera does not verify it, but we send it correctly. */
    fun crc16(data: ByteArray, length: Int = data.size): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    /** 18-byte command: [0..1] type (BE), [2..3] param, [4..5] register, [12..13] response length, [16..17] CRC (LE). */
    fun buildCommand(type: Int, param: Int, register: Int, responseLength: Int): ByteArray {
        val b = ByteArray(COMMAND_SIZE)
        b[0] = (type shr 8).toByte(); b[1] = type.toByte()
        b[2] = param.toByte(); b[3] = (param shr 8).toByte()
        b[4] = register.toByte(); b[5] = (register shr 8).toByte()
        b[12] = responseLength.toByte(); b[13] = (responseLength shr 8).toByte()
        val crc = crc16(b, 16)
        b[16] = crc.toByte(); b[17] = (crc shr 8).toByte()
        return b
    }

    fun readRegister(reg: Int, length: Int) = buildCommand(CMD_READ_REGISTER, PARAM_READ, reg, length)
    /** Reads the camera's current gain (1 byte: 1 = high, 0 = low). Used at connect and to verify [setGain]. */
    fun readGain() = buildCommand(CMD_GAIN, PARAM_READ, 0, 1)
    fun setGain(high: Boolean) = buildCommand(CMD_GAIN, PARAM_GAIN, if (high) 1 else 0, 0)
    fun readDeviceTemp() = buildCommand(CMD_SYSTEM, PARAM_DEVICE_TEMP, 0, 2)
    fun readRealtime(selector: Int) = buildCommand(CMD_REALTIME, PARAM_REALTIME, selector, 2)
    /** VTEMP calibration constants K, N (+ one more): three little-endian int32, each divided by [VTEMP_KN_SCALE]. */
    fun readVtempKn() = buildCommand(CMD_SYSTEM, PARAM_VTEMP_KN, 0, 12)
    fun readDeviceMode() = buildCommand(CMD_READ_REGISTER, PARAM_DEVICE_MODE, 0, 1)
    fun readAutoFfcStatus() = buildCommand(CMD_FFC, PARAM_AUTO_FFC_STATUS, 0, 1)
    /** [what] is [AUTO_FFC_VALUE] (current) or [AUTO_FFC_LIMITS] (allowed range). */
    fun readAutoFfcParam(index: Int, what: Int) = buildCommand(CMD_FFC, PARAM_AUTO_FFC_PARAM, (what shl 8) or index, LEN_AUTO_FFC_PARAM)
    fun readShutterState() = buildCommand(CMD_FFC, PARAM_SHUTTER_STATE, 0, 1)
    fun shutter() = buildCommand(CMD_SHUTTER, PARAM_SHUTTER, 0, 0)
}
