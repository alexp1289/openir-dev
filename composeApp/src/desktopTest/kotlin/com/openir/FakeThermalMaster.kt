package com.openir

import com.openir.device.CameraDeviceProfile
import com.openir.device.UsbConnection
import com.openir.device.thermalmaster.ThermalMasterProtocol as P

/**
 * A scriptable Thermal Master over [UsbConnection]: it answers the vendor control commands (identity registers, gain, telemetry,
 * shutter state, command status) and streams bulk frames whose info line carries a frame counter, an FFC countdown and the
 * sun-protect flags. Every knob is a plain field so a test can script exactly one behaviour. Used by the contract fixture and
 * by [ThermalMasterHardwareTest].
 */
class FakeThermalMaster(val profile: CameraDeviceProfile, val expectedRaw: (Int) -> Int = { 300 * 64 + (it % 97) }) : UsbConnection {
    // ---- scripted device state ----
    /** Text registers as seen on a real P3 (reg 7 = model + serial string); registers 8 / 9 are binary tables there, see [binaryRegisters]. */
    val registers = mutableMapOf(0x01 to "P3", 0x02 to "00.00.02.17", 0x06 to "P30-1A00800061", 0x07 to "P3025043EG090900549")
    val binaryRegisters = mutableMapOf(
        0x08 to byteArrayOf(0xA5.toByte(), 0x35, 0, 0, 0xA5.toByte(), 0x01), 0x09 to byteArrayOf(0, 0, 0x42, 0, 0xA5.toByte(), 0x35),
    )
    var gain = 1                       // 1 = high, 0 = low
    var ignoreGainSet = false
    var deviceTempRaw = 2750           // hundredths of a degree
    var vtempRaw = 3100
    /** A real P3 answers every realtime-status request with the VTEMP value (it has no separate FPC read). */
    /** VTEMP calibration answer 0x1010/0x94: three int32, each divided by 10000 by the host. */
    var vtempKn = intArrayOf(15000, -20000, 100)
    var shutterOpen = true
    /** A real shutter closes for a moment after the trigger command: queue closed, closed, open. Tests that script the shutter themselves switch this off. */
    var autoShutterCycle = true
    /** Next shutter-state answers (1 open, 0 closed); when empty the camera answers [shutterOpen]. */
    val shutterScript = ArrayDeque<Int>()
    /**
     * Status bytes returned by the next status reads (e.g. 1,1,1 = busy three times); when empty the status follows the real P3: a read
     * command reports 2 ("answer ready") after it was sent and 3 once the answer was fetched, a write reports 3.
     */
    val statusScript = ArrayDeque<Int>()
    /** Commands (type shl 8 or param) the camera does not accept: their status reads [rejectedStatus] instead of 2 / 3. */
    val rejected = mutableSetOf<Int>()
    var rejectedStatus = 0
    var counterBigEndian = false
    var frozenCounter = false
    /** Frame indexes during which the info-line counter stands still (as a P3 does around its automatic shutter cycle); afterwards it resumes without the skipped frames. */
    var counterStall: IntRange? = null
    /** When non-zero, the raw scale steps by this many counts [gainStepLagFrames] frames after a gain command (a camera that recalibrates after switching gain). */
    var gainStepRaw = 0
    var gainStepLagFrames = 10
    private var gainCommandFrame = -1
    /** FFC countdown written to the single info-line byte 42 (values above 255 are clamped). */
    var countdown: (frameIndex: Int) -> Int = { 0 }
    /** Read-only status answers: device mode byte, auto-FFC enable byte and the three auto-FFC parameter values (int32 LE). */
    var deviceMode = 1
    var autoFfcEnabled = 1
    var autoFfcParams = intArrayOf(5, 90, 300)
    var sunProtect = false
    var hardwareSunProtect = false
    /** Extra info-line bytes (offset from the start of the first metadata row to value), e.g. the frame-info enable flag and max / min temperatures. */
    var infoLineExtra: Map<Int, Int> = emptyMap()

    // ---- observations ----
    val sentCommands = mutableListOf<ByteArray>()
    var statusReads = 0
    var shutterTriggers = 0

    private val w = profile.width
    private val h = profile.height
    private val total = P.frameBytes(w, h) + 2 * P.MARKER_SIZE
    private val metaStart = P.MARKER_SIZE + 2 * h * w
    private val queue = ArrayDeque<ByteArray>()
    private var frameIndex = 0
    private var lastCommand = ByteArray(P.COMMAND_SIZE)
    private var commandRejected = false
    private var nextStatus = 3

    /** The next bulk read returns a short 12-byte chunk first, like the partial duplicate the camera emits after a shutter move. */
    fun injectPartialFrame() { queue.addFirst(ByteArray(P.MARKER_SIZE)) }

    fun commandsOf(type: Int, param: Int) = sentCommands.filter { ((it[0].toInt() and 0xFF) shl 8 or (it[1].toInt() and 0xFF)) == type && (it[2].toInt() and 0xFF) == param }

    override fun claimInterface(number: Int) = true
    override fun setAlternateSetting(number: Int, alternate: Int) = true

    override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int {
        when {
            requestType == P.REQ_TYPE_OUT_INTERFACE && request == P.REQ_SEND_COMMAND && data != null -> {
                lastCommand = data.copyOf(length); sentCommands += lastCommand
                commandRejected = ((type() shl 8) or u8(2)) in rejected
                nextStatus = if (commandRejected) rejectedStatus else if (u8(2) and 0x80 != 0) 2 else 3
                apply()
            }
            requestType == P.REQ_TYPE_IN_INTERFACE && request == P.REQ_READ_STATUS && data != null -> {
                statusReads++
                data[0] = (statusScript.removeFirstOrNull() ?: nextStatus).toByte()
                return 1
            }
            requestType == P.REQ_TYPE_IN_INTERFACE && request == P.REQ_READ_RESPONSE && data != null -> {
                respond().copyInto(data, 0, 0, minOf(length, data.size)); nextStatus = if (commandRejected) rejectedStatus else 3; return length
            }
        }
        return maxOf(length, 0)
    }

    private fun u8(i: Int) = lastCommand[i].toInt() and 0xFF
    private fun type() = (u8(0) shl 8) or u8(1)

    private fun apply() {
        if (type() == P.CMD_GAIN && u8(2) == P.PARAM_GAIN && !ignoreGainSet) { gain = u8(4); gainCommandFrame = frameIndex }
        if (type() == P.CMD_SHUTTER && u8(2) == P.PARAM_SHUTTER) { shutterTriggers++; if (autoShutterCycle) shutterScript.addAll(listOf(0, 0, 1)) }
    }

    private fun respond(): ByteArray {
        val len = u8(12) or (u8(13) shl 8)
        val out = ByteArray(maxOf(len, 2))
        fun le16(v: Int) { out[0] = v.toByte(); out[1] = (v shr 8).toByte() }
        when {
            type() == P.CMD_READ_REGISTER && u8(2) == P.PARAM_READ -> (binaryRegisters[u8(4)] ?: registers[u8(4)]?.encodeToByteArray())?.copyInto(out)
            type() == P.CMD_GAIN && u8(2) == P.PARAM_READ -> out[0] = gain.toByte()
            type() == P.CMD_SYSTEM && u8(2) == P.PARAM_DEVICE_TEMP -> le16(deviceTempRaw)
            type() == P.CMD_REALTIME && u8(2) == P.PARAM_REALTIME -> le16(vtempRaw)
            type() == P.CMD_SYSTEM && u8(2) == P.PARAM_VTEMP_KN -> vtempKn.forEachIndexed { i, v -> for (k in 0..3) out[4 * i + k] = (v shr (8 * k)).toByte() }
            type() == P.CMD_READ_REGISTER && u8(2) == P.PARAM_DEVICE_MODE -> out[0] = deviceMode.toByte()
            type() == P.CMD_FFC && u8(2) == P.PARAM_AUTO_FFC_STATUS -> out[0] = autoFfcEnabled.toByte()
            type() == P.CMD_FFC && u8(2) == P.PARAM_AUTO_FFC_PARAM -> { val v = autoFfcParams[u8(4)]; for (k in 0..3) out[k] = (v shr (8 * k)).toByte() }
            type() == P.CMD_FFC && u8(2) == P.PARAM_SHUTTER_STATE -> out[0] = (shutterScript.removeFirstOrNull() ?: if (shutterOpen) 1 else 0).toByte()
        }
        return out
    }

    override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int {
        if (queue.isEmpty()) nextFrame()
        val c = queue.removeFirst(); c.copyInto(buffer); return c.size
    }

    private fun nextFrame() {
        val b = ByteArray(total)
        for (m in listOf(0, total - P.MARKER_SIZE)) { b[m + 1] = P.SYNC_START_EVEN.toByte(); for (k in 0..3) b[m + P.CNT1_OFFSET + k] = (frameIndex shr (8 * k)).toByte() }
        val base = P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h)
        val step = if (gainStepRaw != 0 && gainCommandFrame >= 0 && frameIndex >= gainCommandFrame + gainStepLagFrames) (if (gain == 0) -gainStepRaw else gainStepRaw) else 0
        for (i in 0 until w * h) { val v = expectedRaw(i) + step; b[base + 2 * i] = v.toByte(); b[base + 2 * i + 1] = (v shr 8).toByte() }
        fun put16(offset: Int, v: Int) {
            if (counterBigEndian) { b[metaStart + offset] = (v shr 8).toByte(); b[metaStart + offset + 1] = v.toByte() }
            else { b[metaStart + offset] = v.toByte(); b[metaStart + offset + 1] = (v shr 8).toByte() }
        }
        val stall = counterStall
        val counter = when { frozenCounter -> 7; stall == null || frameIndex < stall.first -> frameIndex; frameIndex <= stall.last -> stall.first - 1; else -> frameIndex - (stall.last - stall.first + 1) }
        put16(128, counter)
        b[metaStart + 42] = countdown(frameIndex).coerceIn(0, 255).toByte()
        b[metaStart + 82] = if (sunProtect) 1 else 0
        b[metaStart + 138] = if (hardwareSunProtect) 1 else 0
        for ((o, v) in infoLineExtra) b[metaStart + o] = v.toByte()
        frameIndex++
        var pos = 0
        while (pos < total - P.MARKER_SIZE) { val n = minOf(P.BULK_CHUNK, total - P.MARKER_SIZE - pos); queue.add(b.copyOfRange(pos, pos + n)); pos += n }
        queue.add(b.copyOfRange(total - P.MARKER_SIZE, total))
    }

    override fun clearHalt(endpoint: Int) {}
    override fun close() {}
}
