package com.openirstudio.device.thermalmaster

/**
 * Clean-room protocol constants for the Thermal Master P3 / P1 USB thermal cameras.
 *
 * Only functional facts (IDs, request codes, byte offsets, unit conversions) were extracted from
 * publicly documented captures; all code in this project is original. Reference clones live in
 * `_reference/` which is git-ignored and never committed.
 */
object ThermalMasterProtocol {
    const val VENDOR_ID = 0x3474
    const val PRODUCT_ID_P3 = 0x45A2
    const val PRODUCT_ID_P1 = 0x45C2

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
    const val CMD_STREAM_CONTROL = 0x012F
    const val CMD_SHUTTER = 0x0136
    const val PARAM_READ = 0x0081
    const val PARAM_GAIN = 0x0041
    const val PARAM_SHUTTER = 0x0043
    const val REG_MODEL = 0x01
    const val REG_FIRMWARE = 0x02

    // Delays mandated by the camera start sequence (without them it accepts commands but never streams)
    const val DELAY_BEFORE_STREAM_IFACE_MS = 1_000L
    const val DELAY_CAMERA_READY_MS = 2_000L

    // Frame transport
    const val MARKER_SIZE = 12
    const val BULK_CHUNK = 16_384
    const val NATIVE_FPS = 25
    const val AUTO_NUC_INTERVAL_SECONDS = 90
    /** Mechanical shutter (NUC) cycle: hold last genuine frame for about this long. */
    const val NUC_HOLD_MS = 500L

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
    fun startStream() = buildCommand(CMD_STREAM_CONTROL, PARAM_READ, 0, 1)
    fun setGain(high: Boolean) = buildCommand(CMD_STREAM_CONTROL, PARAM_GAIN, if (high) 1 else 0, 0)
    fun shutter() = buildCommand(CMD_SHUTTER, PARAM_SHUTTER, 0, 0)
}
