package com.openir.device.thermalmaster

import com.openir.diag.LogLevel
import com.openir.diag.LogMeta
import com.openir.diag.OpenIrLogger
import com.openir.device.*
import com.openir.device.thermalmaster.ThermalMasterProtocol as P
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * What the camera's status byte said about a command: [DONE] = 2 or 3 (success), [BUSY_TIMEOUT] = still 1 after the poll limit,
 * [ERROR] = any other value (0, 0xFF: the command was not accepted), [UNVERIFIED] = the status could not be read at all.
 * Never fatal: a command that was not confirmed is logged and recorded, and the camera keeps streaming, because a control command
 * must never be able to take video away. Only confirmed answers are trusted for gain, shutter and telemetry values.
 */
internal enum class CommandStatus { DONE, UNVERIFIED, BUSY_TIMEOUT, ERROR }

/**
 * Shared bulk-stream engine for Thermal Master cameras that speak the raw radiometric bulk protocol (P3, P1).
 * Everything size-dependent is read from [profile]; model-specific facts (VID/PID, resolution, ranges, equations) live
 * only in each model's own package (`p3/`, `p1/`), which supply the profile and the opted-in [features] through a thin subclass.
 * Internal on purpose: nothing outside `device/thermalmaster/` may depend on it.
 */
internal abstract class ThermalMasterBulkDriver(
    private val connection: UsbConnection,
    final override val profile: CameraDeviceProfile,
    private val features: ThermalMasterFeatures = ThermalMasterFeatures.Legacy,
    clockMs: (() -> Long)? = null,
    /** Pause used by the start-up sequence and the status back-off; tests replace it so they need no real waiting. */
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : ThermalCameraDriver {
    private val w = profile.width
    private val h = profile.height
    private val payload = P.frameBytes(w, h)
    private val total = payload + 2 * P.MARKER_SIZE          // start marker + pixels + end marker
    private val metaStart = P.MARKER_SIZE + 2 * h * w         // first metadata row (the info line)
    private val frameBuf = ByteArray(total)
    private val chunk = ByteArray(P.BULK_CHUNK)
    @Volatile private var gain = GainMode.HIGH
    /** True once the camera itself told us its gain (at connect or in a verified read-back). */
    @Volatile private var gainConfirmed = false
    override val reportedGain: GainMode? get() = if (gainConfirmed) gain else null
    private var serial = 0L
    private var consecutiveTimeouts = 0
    private var chipId: String? = null
    private var compileDate: String? = null
    private var firmwareVersion: String? = null
    /** Register 7 on a real P3: model + serial string (matches the USB descriptor serial). */
    private var serialNumber: String? = null
    private var gainAtConnect: GainMode? = null
    /** Armed after open() and setGain(): the next valid frame logs its markers + metadata rows once. */
    private var dumpNextFrame = true

    /** Control transfers share one command / status state machine on the camera, so only one transaction may run at a time. */
    private val commandLock = Mutex()
    private val infoLine = if (features.hardwareNuc) ThermalMasterInfoLine() else null
    private val clock: () -> Long = clockMs ?: defaultClock()
    private val tracker = ThermalMasterNucTracker(clock)
    /** Passive record of what this driver read, for the Debug Logs export (hardware-verification block). Never sends a command. */
    private val diag = ThermalMasterDiagnostics(clock)
    private val diagnosticsEnabled = features.telemetry || features.hardwareNuc
    private var infoLineLogged = false
    private val statusTrace = ThermalMasterStatusTrace(clock)
    private var sceneProbeAt = -1L
    private var nucHeld = 0
    private var lastShutterRaw: Int? = null
    private var lastMean: Int? = null
    private var lastVtempRaw: Int? = null
    private var lastStallPollAt = -1L
    private val gainTransition = ThermalMasterGainTransition(clock)
    /** Gain the camera streamed before the latest gain command; frames carry it until the new raw scale arrives. */
    private var gainBeforeSwitch: GainMode? = null
    /** Time and name of the latest control transfer: a hold that starts right after one points to a transport hiccup rather than a shutter cycle. */
    @Volatile private var lastControlAt = -1L
    private var lastResyncBytes = 0
    private var lastResyncPos = 0
    @Volatile private var lastControlName: String? = null

    override val nucPhase: NucPhase get() = tracker.phase

    /** Raw status bytes seen while waiting for the latest command (callers hold [commandLock]). */
    private val statusBytes = ArrayList<Int>()
    /** Commands whose non-zero status has already been warned about once (later ones stay at debug level). */
    private val warnedStatus = HashSet<String>()

    // ---- command / status / response helpers (callers hold [commandLock]) ----
    private suspend fun sendLocked(cmd: ByteArray, record: Boolean = true): CommandStatus {
        lastControlAt = clock(); lastControlName = cmdName(cmd)
        val n = connection.controlTransfer(P.REQ_TYPE_OUT_INTERFACE, P.REQ_SEND_COMMAND, 0, P.INTERFACE_CONTROL, cmd, cmd.size, 1000)
        check(n >= 0) { "command write failed" }
        val status = awaitStatus(cmd)
        if (record && diagnosticsEnabled) diag.onWire(cmdName(cmd), cmd, statusBytes.toList(), null, -1, emptyList())
        return status
    }

    /**
     * Reads the status byte after a command, as the vendor library does: 1 = busy (wait 1 ms, poll again, bounded), 2 or 3 = success,
     * anything else = not accepted. The outcome is logged (a warning the first time per command) and recorded, never thrown.
     */
    private suspend fun awaitStatus(cmd: ByteArray): CommandStatus {
        statusBytes.clear()
        val buf = ByteArray(1)
        if (!features.statusPolling) { connection.controlTransfer(P.REQ_TYPE_IN_INTERFACE, P.REQ_READ_STATUS, 0, P.INTERFACE_CONTROL, buf, 1, 1000); return CommandStatus.UNVERIFIED }
        var polls = 0
        val name = cmdName(cmd)
        while (true) {
            buf[0] = 0
            val n = connection.controlTransfer(P.REQ_TYPE_IN_INTERFACE, P.REQ_READ_STATUS, 0, P.INTERFACE_CONTROL, buf, 1, 1000)
            if (n < 1) {
                OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.status.read", "Command status could not be read (transfer returned $n); continuing", meta())
                if (diagnosticsEnabled) diag.onStatus(name, polls, null, "unreadable")
                return CommandStatus.UNVERIFIED
            }
            val raw = buf[0].toInt() and 0xFF
            if (statusBytes.size < MAX_STATUS_BYTES) statusBytes.add(raw)
            when (raw) {
                P.STATUS_DATA_READY, P.STATUS_COMPLETE -> { if (diagnosticsEnabled && polls > 0) diag.onStatus(name, polls, raw, "done"); return CommandStatus.DONE }
                P.STATUS_BUSY -> {
                    if (++polls >= P.STATUS_MAX_BUSY_POLLS) {
                        OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.status.busy", "Camera still reports busy after $polls status polls for command $name; continuing", meta())
                        if (diagnosticsEnabled) diag.onStatus(name, polls, raw, "busy-timeout")
                        return CommandStatus.BUSY_TIMEOUT
                    }
                    sleep(P.STATUS_RETRY_DELAY_MS)
                }
                else -> {
                    val msg = "Command $name returned unexpected status 0x${raw.hex2()} (success is 0x02 / 0x03); continuing, its answer is not trusted"
                    if (warnedStatus.add(name)) OpenIrLogger.w(TAG, msg, meta()) else OpenIrLogger.throttled(LogLevel.DEBUG, TAG, "$TAG.status.$name", msg, meta())
                    if (diagnosticsEnabled) diag.onStatus(name, polls, raw, "error-status")
                    return CommandStatus.ERROR
                }
            }
        }
    }

    /**
     * Writes [cmd], then returns the camera's [length]-byte answer, or null when it could not be fetched. With [requireConfirmed]
     * (the default) the answer is also null when the camera did not confirm the command with status 2 then 3, so a value that was
     * never really answered (all zeros) can never be taken for a reading; identity text is validated by its content instead.
     */
    private suspend fun readLocked(cmd: ByteArray, length: Int, requireConfirmed: Boolean = true): ByteArray? {
        val sent = sendLocked(cmd, record = false)
        val sendStatus = statusBytes.toList()
        val out = ByteArray(length)
        val n = connection.controlTransfer(P.REQ_TYPE_IN_INTERFACE, P.REQ_READ_RESPONSE, 0, P.INTERFACE_CONTROL, out, length, 1000)
        val fetched = awaitStatus(cmd)
        if (diagnosticsEnabled) diag.onWire(cmdName(cmd), cmd, sendStatus, out, n, statusBytes.toList())
        if (n < 1) { OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.response.${cmdName(cmd)}", "No answer to command ${cmdName(cmd)} (transfer returned $n, send status was $sent)", meta()); return null }
        val confirmed = !features.statusPolling || (sent == CommandStatus.DONE && fetched == CommandStatus.DONE)
        return if (confirmed || !requireConfirmed) out else null
    }
    private suspend fun send(cmd: ByteArray): CommandStatus = commandLock.withLock { sendLocked(cmd) }
    private suspend fun read(cmd: ByteArray, length: Int, requireConfirmed: Boolean = true): ByteArray? = commandLock.withLock { readLocked(cmd, length, requireConfirmed) }

    private fun cmdName(cmd: ByteArray) = "0x" + "%02x%02x".format(cmd[0].toInt() and 0xFF, cmd[1].toInt() and 0xFF) + "/0x" + "%02x".format(cmd[2].toInt() and 0xFF)
    private fun Int.hex2() = toString(16).padStart(2, '0')

    /** Reads an identity register, records its raw bytes and decoded text for the export, and returns the text (null when absent / non-text). */
    private suspend fun readIdentity(reg: Int, length: Int, label: String): String? {
        val raw = runCatching { read(P.readRegister(reg, length), length, requireConfirmed = false) }.getOrNull()
        val text = raw?.let { printable(it) }
        if (diagnosticsEnabled) diag.onRegister(reg, label, raw, text)
        return text
    }

    /** The camera's current gain, or null when it cannot be read. */
    private suspend fun readGain(source: String = "read"): GainMode? = readGainLocked(source) { read(P.readGain(), 1) }

    private inline fun readGainLocked(source: String, fetch: () -> ByteArray?): GainMode? {
        val raw = fetch()?.let { it[0].toInt() and 0xFF }
        if (diagnosticsEnabled) diag.onGainRead(source, raw)
        val mode = when (raw) { 1 -> GainMode.HIGH; 0 -> GainMode.LOW; else -> null }
        // Only a read-back that checks a command is a problem when it disagrees; at connect the driver has no gain yet, so a difference is expected.
        val checking = source.startsWith("verify")
        when {
            raw == null -> OpenIrLogger.log(if (checking) LogLevel.WARN else LogLevel.INFO, TAG, "Gain read-back ($source) failed: no confirmed answer; driver gain stays $gain (confirmed=$gainConfirmed)", meta())
            mode == null -> OpenIrLogger.w(TAG, "Gain read-back ($source) returned unexpected value $raw (expected 0 = low, 1 = high)", meta())
            mode != gain -> OpenIrLogger.log(if (checking) LogLevel.WARN else LogLevel.INFO, TAG, "Gain read-back ($source): camera reports $mode (raw $raw), driver had $gain", meta())
            else -> OpenIrLogger.i(TAG, "Gain read-back ($source): $mode (raw $raw)", meta())
        }
        return mode
    }

    override suspend fun open() {
        info("Handshake 1/7: claim control + stream interfaces")
        if (!connection.claimInterface(P.INTERFACE_CONTROL) || !connection.claimInterface(P.INTERFACE_STREAM)) {
            throw UsbIoException("Could not claim camera interfaces")
        }
        info("Handshake 2/7: identify (read chip id, firmware revision" + if (features.identityRegisters) ", firmware version, serial number)" else ")")
        // The first register read also wakes the command channel. All reads use the control channel before the stream interface
        // is activated, so they can never race the bulk loop on the video endpoint. A failed / non-text answer just leaves a field unknown.
        chipId = readIdentity(P.REG_CHIP_ID, P.LEN_CHIP_ID, "Chip ID")
        compileDate = readIdentity(P.REG_FIRMWARE_COMPILE_DATE, P.LEN_FIRMWARE_COMPILE_DATE, "Firmware revision")
        if (features.identityRegisters) {
            firmwareVersion = readIdentity(P.REG_FIRMWARE_VERSION, P.LEN_IDENTITY_TEXT, "Firmware version")
            serialNumber = readIdentity(P.REG_SERIAL_STRING, P.LEN_IDENTITY_TEXT, "Model / serial number string")
            // Registers 8 and 9 hold binary calibration / sensor tables on a real P3, not text: kept raw for the hardware-verification block only.
            readIdentity(P.REG_BINARY_TABLE_A, P.LEN_IDENTITY_TEXT, "Binary table (calibration)")
            readIdentity(P.REG_BINARY_TABLE_B, P.LEN_IDENTITY_TEXT, "Binary table (sensor)")
            info("Identity: firmware ${firmwareVersion ?: "not reported"}, serial ${if (serialNumber != null) "read" else "not reported"}")
        }
        info("Chip id: ${chipId ?: "not reported (non-text or empty)"}; firmware revision: ${compileDate ?: "not reported"}")
        info("Handshake 3/7: read the camera's current gain")
        gainAtConnect = runCatching { readGain("at connect") }.getOrNull()
        gainAtConnect?.let { gain = it; gainConfirmed = true }
        info("Gain at connect: ${gainAtConnect ?: "unreadable"}")
        sleep(P.DELAY_BEFORE_STREAM_IFACE_MS)
        info("Handshake 4/7: activate stream interface (alt ${P.ALT_STREAM_ACTIVE})")
        if (!connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_ACTIVE)) warn("Stream alternate setting was rejected")
        info("Handshake 5/7: start-stream interface request")
        connection.controlTransfer(P.REQ_TYPE_OUT_DEVICE, P.REQ_START_STREAM_INTERFACE, 0, P.START_STREAM_INDEX, null, 0, 1000)
        sleep(P.DELAY_CAMERA_READY_MS)
        info("Handshake 6/7: flush stream endpoint")
        connection.bulkRead(P.ENDPOINT_VIDEO_IN, chunk, P.BULK_CHUNK, 100) // expected to time out / flush
        info("Handshake 7/7: final gain read (start-stream confirmation)")
        runCatching { readGain("handshake step 7") }.getOrNull()?.let { if (it != gain) info("Gain changed during start-up: $gain -> $it"); gain = it; gainConfirmed = true }
        dumpNextFrame = true
        infoLine?.reset(); tracker.reset(); infoLineLogged = false; statusTrace.reset(); gainTransition.reset(); gainBeforeSwitch = null; lastControlAt = -1L; lastControlName = null; sceneProbeAt = -1L; lastShutterRaw = null; lastMean = null; lastVtempRaw = null; lastStallPollAt = -1L
        if (diagnosticsEnabled) {
            if (!features.readDeviceTemp) diag.onSkipped("Device temp 0x1010/0x91", "not polled: this camera answers it with command status 0x04 (rejected)")
            if (!features.readVtempKn) diag.onSkipped("VTEMP K/N 0x1010/0x94", "not read: this camera answers it with command status 0x04 (rejected)")
        }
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
                lastResyncBytes = n; lastResyncPos = pos
                pos = 0; resynced = true; continue
            }
            chunk.copyInto(frameBuf, pos, 0, n)
            pos = end
        }
        if (le32(frameBuf, P.CNT1_OFFSET) != le32(frameBuf, total - P.MARKER_SIZE + P.CNT1_OFFSET)) {
            OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.counter", "Frame start / end counters differ; frame dropped", meta(P.ENDPOINT_VIDEO_IN))
            return null
        }
        var hardware: FrameHardwareStatus? = null
        var facts: FrameFacts? = null
        if (infoLine != null) {
            hardware = infoLine.decode(frameBuf, metaStart)
            facts = FrameScan.scan(frameBuf, P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h), w * h, le32(frameBuf, P.CNT1_OFFSET), (frameBuf[P.CNT3_OFFSET].toInt() and 0xFF) or ((frameBuf[P.CNT3_OFFSET + 1].toInt() and 0xFF) shl 8), lastShutterRaw, lastVtempRaw, tracker.phase == NucPhase.RUNNING)
            diag.onInfoLine(
                frameBuf.copyOfRange(metaStart, minOf(metaStart + ThermalMasterDiagnostics.SLICE_BYTES, total - P.MARKER_SIZE)), infoLine.byteOrderLabel,
                hardware?.let { "counter=${it.frameCounter} countdown=${it.ffcCountdown} sunProtect=${it.sunProtect} hardwareSunProtect=${it.hardwareSunProtect} phase=${it.nucPhase}" },
            )
            for (e in statusTrace.observe(hardware, facts)) OpenIrLogger.log(e.level, TAG, e.message, meta())
            pollShutterDuringStall()
            if (hardware != null && !infoLineLogged) { infoLineLogged = true; info("Frame info line validated against the frame counter; the camera's shutter state now drives the NUC hold") }
            // The partial data left in the pipe by the start-up flush is not a shutter event: only a resync after a delivered frame is.
            if (resynced && serial == 0L) return null
            if (holdForShutter(hardware, resynced)) return null
        } else if (resynced) return null // first complete frame after a shutter resync is dropped to stay glitch-free
        if (dumpNextFrame) { dumpNextFrame = false; logHeaderDump() }
        val raw = IntArray(w * h)
        val base = P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h)
        for (i in raw.indices) raw[i] = (frameBuf[base + 2 * i].toInt() and 0xFF) or ((frameBuf[base + 2 * i + 1].toInt() and 0xFF) shl 8)
        if (infoLine != null) {
            sampleExtrema(raw); probeScene(raw)
            facts?.let { lastMean = it.mean; gainTransition.observe(it.mean, serial, it.hash)?.let { m -> info(m) } }
        }
        // While the camera still repeats / streams the previous scale after a gain command, the frame keeps the previous gain label: its counts are only valid for that gain.
        val label = if (gainTransition.running) gainBeforeSwitch ?: gain else gain
        return ThermalFrame(profile, label, raw, serial++, hardware)
    }

    /**
     * Diagnostics only, every [SCENE_PROBE_MS]: aggregate statistics of the raw matrix (min / max / mean and what fraction lies at or
     * above [SCENE_PROBE_RAW]) next to the gain in use. Sends nothing and logs no pixel data. It exists to audit, from a capture,
     * what raw range each gain really produces before any automatic gain rule is considered.
     */
    private fun probeScene(raw: IntArray) {
        val now = clock()
        if (sceneProbeAt >= 0 && now - sceneProbeAt < SCENE_PROBE_MS) return
        sceneProbeAt = now
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE; var sum = 0L; var above = 0
        for (v in raw) { if (v < lo) lo = v; if (v > hi) hi = v; sum += v; if (v >= SCENE_PROBE_RAW) above++ }
        val pct = 100.0 * above / raw.size
        val sorted = raw.copyOf().also { it.sort() }
        val n = sorted.size
        // Mean of the central 5x5 block: aim at one object to read its raw value without the noise of a single pixel.
        var cs = 0L; var cn = 0
        for (dy in -2..2) for (dx in -2..2) { val x = w / 2 + dx; val y = h / 2 + dy; if (x in 0 until w && y in 0 until h) { cs += raw[y * w + x]; cn++ } }
        OpenIrLogger.i(TAG, "Scene probe: gain=$gain raw min=$lo p1=${sorted[n / 100]} p50=${sorted[n / 2]} p99=${sorted[n * 99 / 100]} max=$hi mean=${sum / n} centre5x5=${if (cn > 0) cs / cn else -1} atOrAbove$SCENE_PROBE_RAW=${"%.2f".format(pct)}% quiet=${inQuietWindow()} gainVerifyPending=$gainVerifyPending", meta())
    }

    /** While the info-line counter stands still, polls the read-only shutter state every [P.STALL_SHUTTER_POLL_MS] ms and hands the answer to the stall report. */
    private suspend fun pollShutterDuringStall() {
        if (!features.stallShutterPolling || !statusTrace.stalling || tracker.phase == NucPhase.RUNNING || inQuietWindow()) return
        val now = clock()
        if (lastStallPollAt >= 0 && now - lastStallPollAt < P.STALL_SHUTTER_POLL_MS) return
        lastStallPollAt = now
        when (runCatching { readShutterState("stall poll") }.getOrNull()) {
            ShutterState.CLOSED -> statusTrace.onShutterSample(P.SHUTTER_CLOSED)
            ShutterState.OPEN -> statusTrace.onShutterSample(P.SHUTTER_OPEN)
            else -> {}
        }
    }

    /** Diagnostics only: raw matrix value at the info line's max / min pixel positions (little-endian fields at 141/143/145 and 147/149/151, enable byte 140). */
    private fun sampleExtrema(raw: IntArray) {
        if (inQuietWindow() || gainVerifyPending) return // frames right after a gain command may still be in the previous gain
        val b = metaStart
        if (frameBuf[b + 140].toInt() == 0) return
        fun u(o: Int) = (frameBuf[b + o].toInt() and 0xFF) or ((frameBuf[b + o + 1].toInt() and 0xFF) shl 8)
        val mx = u(141); val my = u(143); val nx = u(147); val ny = u(149)
        if (mx >= w || my >= h || nx >= w || ny >= h) return
        diag.onExtrema(gain.name, raw[my * w + mx], u(145), raw[ny * w + nx], u(151))
    }

    /** Advances the NUC tracker with this frame; true = the frame belongs to a shutter cycle and must be discarded (the last genuine frame stays on screen). */
    private suspend fun holdForShutter(hardware: FrameHardwareStatus?, resynced: Boolean): Boolean {
        val before = tracker.phase
        tracker.onFrame(hardware, resynced)
        if (tracker.phase == NucPhase.IMMINENT && before == NucPhase.IDLE) { info("Pre-shutter: camera countdown is within ${ThermalMasterInfoLine.IMMINENT_TICKS} tick(s) of the next shutter cycle (countdown=${hardware?.ffcCountdown})"); diag.onPreShutter() }
        else if (tracker.phase == NucPhase.IDLE) diag.onPreShutterCleared()
        if (tracker.phase != NucPhase.RUNNING) return false
        if (before != NucPhase.RUNNING) { info("NUC hold started: ${tracker.lastReason}; last control transfer ${lastControlName ?: "none"} ${if (lastControlAt >= 0) "${clock() - lastControlAt} ms ago" else ""}; counter stall running=${statusTrace.stalling}; last stall ended ${statusTrace.msSinceStallEnd()?.let { "$it ms ago" } ?: "never"}; latest resync packet $lastResyncBytes bytes at $lastResyncPos"); diag.onNucStart(tracker.lastReason) }
        if (tracker.needsShutterPoll()) tracker.onShutterState(if (inQuietWindow()) null else runCatching { readShutterState("NUC hold") }.getOrNull())
        val held = tracker.holdFrame()
        if (held) nucHeld++
        if (held) diag.onNucHeldFrame() else { info("NUC hold ended: ${tracker.lastReason}; shutter seen closed=${tracker.sawClosed} in ${tracker.pollCount} polls; phase before=$before gain=$gain frames held=${nucHeld}"); nucHeld = 0; diag.onNucEnd(tracker.lastReason) }
        return held
    }

    private suspend fun readShutterState(source: String): ShutterState? = shutterOf(read(P.readShutterState(), 1), source)

    /** Maps the shutter-state answer and records it (raw byte + meaning) for the export. */
    private fun shutterOf(answer: ByteArray?, source: String): ShutterState? {
        val raw = answer?.let { it[0].toInt() and 0xFF }
        val state = raw?.let { when (it) { P.SHUTTER_CLOSED -> ShutterState.CLOSED; P.SHUTTER_OPEN -> ShutterState.OPEN; else -> ShutterState.UNKNOWN } }
        if (diagnosticsEnabled) diag.onShutterPoll(raw, state, source)
        when {
            raw == null -> OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.shutter.unreadable", "Shutter state read ($source) was not confirmed by the camera", meta())
            state == ShutterState.UNKNOWN -> OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.shutter.unknown", "Shutter state read ($source) returned unexpected value $raw (0 = closed, 1 = open)", meta())
            raw != lastShutterRaw -> OpenIrLogger.i(TAG, "Shutter state ($source): ${lastShutterRaw?.let { "$it -> " } ?: ""}$raw = $state", meta())
        }
        if (raw != null) lastShutterRaw = raw
        return state
    }

    /** Consecutive unconfirmed answers per telemetry field (0 device temp, 1 VTEMP, 2 shutter state, 3 VTEMP K/N); a refused field is dropped from polling. */
    private val telemetryFailures = IntArray(TELEMETRY_FIELDS)
    private var vtempKnRead = false
    private var statusReadsDone = false
    private var telemetryPolls = 0
    /** The latest telemetry, served while the control channel is quiet so the Diagnostics card does not blank out. */
    @Volatile private var lastTelemetry: CameraTelemetry? = null

    /** One telemetry read that gives up on a field the camera keeps refusing (a firmware may not support it while streaming), so it stops costing bus time. */
    private suspend fun telemetryField(index: Int, name: String, cmd: ByteArray, length: Int): ByteArray? {
        if (telemetryFailures[index] >= P.TELEMETRY_MAX_FAILURES) return null
        val answer = readLocked(cmd, length)
        if (answer != null) telemetryFailures[index] = 0
        else if (++telemetryFailures[index] == P.TELEMETRY_MAX_FAILURES) {
            val msg = "Telemetry field $name (${cmdName(cmd)}) was not confirmed ${P.TELEMETRY_MAX_FAILURES} times in a row (status ${statusBytes.joinToString(" ") { it.hex2() }}); no longer polled this session"
            OpenIrLogger.w(TAG, msg, meta()); if (diagnosticsEnabled) diag.onNote(msg)
        }
        return answer
    }

    // ---- control-channel quiet window (see ThermalMasterFeatures.gainQuietMs) ----
    @Volatile private var quietUntil: Long? = null
    private var gainVerifyPending = false
    private var quietSkips = 0

    /** True while the camera is recalibrating after a gain command: no control transfer may be sent. */
    private fun inQuietWindow(): Boolean = quietUntil?.let { clock() < it } == true

    private suspend fun verifyGainAfterQuietWindow() {
        gainVerifyPending = false
        val reported = runCatching { readGainLocked("verify after quiet window") { readLocked(P.readGain(), 1) } }.getOrNull()
        when {
            reported == null -> info("Gain verification after the quiet window was not confirmed; keeping $gain")
            reported == gain -> { gainConfirmed = true; info("Gain $gain verified after the quiet window") }
            else -> { OpenIrLogger.w(TAG, "Gain after the quiet window is $reported although $gain was requested; following the camera", meta()); gain = reported; gainConfirmed = true }
        }
    }

    override suspend fun readTelemetry(): CameraTelemetry? {
        if (!features.telemetry) return null
        // Checked before taking the command lock: a poll must never queue behind (or break) a gain change in progress.
        if (inQuietWindow()) {
            if (++quietSkips == 1 && diagnosticsEnabled) diag.onNote("telemetry polling paused: control channel quiet after the gain command")
            return lastTelemetry
        }
        return commandLock.withLock {
            quietSkips = 0
            if (gainVerifyPending) verifyGainAfterQuietWindow()
            val temp = if (features.readDeviceTemp) telemetryField(0, "device temperature", P.readDeviceTemp(), 2)?.let { u16le(it) } else null
            val vtemp = telemetryField(1, "sensor VTEMP", P.readRealtime(P.REALTIME_SENSOR_VTEMP), 2)?.let { u16le(it) }
            vtemp?.let { lastVtempRaw = it }
            val shutter = if (telemetryFailures[2] >= P.TELEMETRY_MAX_FAILURES) null else shutterOf(telemetryField(2, "shutter state", P.readShutterState(), 1), "telemetry poll")
            if (features.readVtempKn && !vtempKnRead) telemetryField(3, "VTEMP K/N", P.readVtempKn(), 12)?.let { vtempKnRead = true; if (diagnosticsEnabled) diag.onVtempKn(it) }
            if (features.statusReads && !statusReadsDone) readStatusOnce()
            if (diagnosticsEnabled) diag.onTelemetry(temp, vtemp)
            telemetryPolls++
            OpenIrLogger.throttled(LogLevel.INFO, TAG, "$TAG.telemetry.summary",
                "Telemetry poll #$telemetryPolls: deviceTemp ${if (!features.readDeviceTemp) "not polled (camera rejects 0x1010/0x91)" else "raw=${temp ?: "n/a"} -> ${temp?.let { "%.2f C".format(deviceTempCelsius(it)) } ?: "n/a"}"}, VTEMP raw=${vtemp ?: "n/a"}, shutter=${shutter ?: "n/a"}, fieldFailures=${telemetryFailures.joinToString(",")}, gain=$gain",
                meta(), TELEMETRY_LOG_MS)
            temp?.let { t -> deviceTempCelsius(t).let { c -> if (c < -40.0 || c > 120.0) OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.telemetry.range", "Device temperature raw=$t decodes to ${"%.1f".format(c)} C, outside the plausible -40..120 C range", meta()) } }
            CameraTelemetry(deviceTempC = temp?.let(::deviceTempCelsius), sensorTempRaw = vtemp, shutter = shutter).takeUnless { it.isEmpty }.also { lastTelemetry = it }
        }
    }

    /** Read-only, once per session; callers hold [commandLock] and have checked the quiet window. */
    private suspend fun readStatusOnce() {
        statusReadsDone = true
        val mode = telemetryField(4, "device mode", P.readDeviceMode(), 1)?.let { it[0].toInt() and 0xFF }
        val autoFfc = telemetryField(5, "auto-FFC status", P.readAutoFfcStatus(), 1)?.let { it[0].toInt() and 0xFF }
        val params = listOf(P.AUTO_FFC_PARAM_THRESHOLD, P.AUTO_FFC_PARAM_MIN_INTERVAL, P.AUTO_FFC_PARAM_MAX_INTERVAL).mapIndexed { i, idx ->
            telemetryField(6 + i, "auto-FFC parameter $idx", P.readAutoFfcParam(idx, P.AUTO_FFC_VALUE), P.LEN_AUTO_FFC_PARAM)
        }
        fun hexOf(b: ByteArray?) = b?.joinToString(" ") { (it.toInt() and 0xFF).hex2() } ?: "unreadable"
        params.forEachIndexed { i, p -> info("Status read auto-FFC parameter $i (current, raw bytes ${hexOf(p)}${p?.takeIf { it.size >= 4 }?.let { b -> ", int32 LE=" + ((b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 24)) } ?: ""}; last status bytes ${statusBytes.joinToString(" ") { it.hex2() }})") }
        info("Status reads: device mode ${P.deviceModeName(mode)}, auto-FFC ${autoFfc?.let { if (it == 1) "enabled" else if (it == 0) "disabled" else "unexpected value $it" } ?: "unreadable"}")
        if (mode == 3 || mode == 4) OpenIrLogger.w(TAG, "Camera reports device mode ${P.deviceModeName(mode)}; streaming may be unreliable", meta())
        if (diagnosticsEnabled) diag.onStatusReads(mode, autoFfc, params)
    }

    override fun diagnosticReport(): List<String> =
        if (!diagnosticsEnabled) emptyList() else diag.report(LogMeta.vidPid(profile.vendorId, profile.productId), gain.name)

    /** One-shot diagnostic: start marker, metadata rows (h..h+1) and end marker as hex, to verify gain telemetry. No pixel data. */
    private fun logHeaderDump() {
        fun hex(from: Int, len: Int) = (from until from + len).joinToString(" ") { v -> (frameBuf[v].toInt() and 0xFF).hex2() }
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
        profile, state, firmwareVersion = firmwareVersion, serialNumber = serialNumber?.let(::sanitizeUsbSerial),
        extras = listOfNotNull(
            chipId?.let { "Chip ID" to it }, compileDate?.let { "Firmware revision" to it },
            gainAtConnect?.let { "Gain at connect" to it.label },
        ),
    )

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    override suspend fun setGain(gain: GainMode) {
        commandLock.withLock {
            if (features.gainQuietMs > 0) setGainQuiet(gain) else setGainWithReadBack(gain)
        }
        dumpNextFrame = true
    }

    /** Sends the gain command, then keeps the control channel silent for the camera's recalibration; the gain is verified once afterwards. */
    private suspend fun setGainQuiet(gain: GainMode) {
        quietUntil?.let { until -> val wait = until - clock(); if (wait > 0) { info("Previous gain change still settling; waiting $wait ms before the next command"); sleep(wait) } }
        sendLocked(P.setGain(gain == GainMode.HIGH)) // status is advisory; a transport failure still throws
        if (gain != this.gain) { gainBeforeSwitch = this.gain; gainTransition.onCommand(gain.name, lastMean) }
        this.gain = gain; gainConfirmed = true // the camera now streams in this gain: report it right away
        gainVerifyPending = true; quietSkips = 0
        quietUntil = clock() + features.gainQuietMs
        info("Gain set to $gain; control channel quiet for ${features.gainQuietMs} ms while the camera recalibrates (no read-back, telemetry or shutter-state polls)")
        if (diagnosticsEnabled) diag.onNote("gain $gain sent; control channel quiet for ${features.gainQuietMs} ms")
    }

    /** Immediate read-back, for cameras that answer right after a gain change. */
    private suspend fun setGainWithReadBack(gain: GainMode) {
        var attempt = 0
        while (true) {
            sendLocked(P.setGain(gain == GainMode.HIGH)) // status is advisory; a transport failure still throws
            gainBeforeSwitch = null; gainTransition.onCommand(gain.name, lastMean) // cameras that answer at once: frames carry the new label immediately (measured only)
            val reported = runCatching { readGainLocked("verify after set $gain") { readLocked(P.readGain(), 1) } }.getOrNull()
            if (reported == null) { this.gain = gain; gainConfirmed = false; info("Gain set to $gain (read-back unavailable)"); break }
            if (reported == gain) { this.gain = gain; gainConfirmed = true; info("Gain set to $gain (verified by read-back)"); break }
            if (++attempt >= 2) {
                this.gain = reported; gainConfirmed = true // frames must carry the gain the camera really uses
                OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.gain.verify", "Gain read-back mismatch: asked for $gain, camera reports $reported", meta())
                break
            }
        }
    }

    override suspend fun triggerShutter() {
        if (inQuietWindow()) { OpenIrLogger.w(TAG, "Shutter command ignored: the camera is recalibrating after a gain change", meta()); return }
        send(P.shutter())
        if (features.hardwareNuc) tracker.requestUserCycle()
        info("NUC shutter command sent")
    }

    override fun close() {
        info("Driver closing (stream interface to idle)")
        runCatching { connection.setAlternateSetting(P.INTERFACE_STREAM, P.ALT_STREAM_IDLE) }
        runCatching { connection.close() }
    }

    /** Lifecycle, protocol errors and throttled frame anomalies go through [OpenIrLogger] tagged with this driver's id. */
    private fun meta(endpoint: Int? = null) = LogMeta.of(vidPid = LogMeta.vidPid(profile.vendorId, profile.productId), frameSerial = serial, gainMode = gain.name, usbEndpoint = endpoint?.let { "0x" + it.toString(16) })
    private fun info(m: String) = OpenIrLogger.i(TAG, m, meta())
    private fun warn(m: String) = OpenIrLogger.w(TAG, m, meta())

    companion object {
        private const val TAG = "thermalmaster"
        private const val MAX_STATUS_BYTES = 8
        private const val TELEMETRY_LOG_MS = 30_000L
        private const val SCENE_PROBE_MS = 10_000L
        /** Raw count used only as a reporting threshold in the scene probe (about 170 C on the high-gain scale); it never switches anything. */
        private const val SCENE_PROBE_RAW = 28361
        private const val STATUS_READ_FIELDS = 5 // device mode, auto-FFC status, 3 auto-FFC parameters (current values)
        private const val TELEMETRY_FIELDS = 4 + STATUS_READ_FIELDS
        private fun defaultClock(): () -> Long { val start = TimeSource.Monotonic.markNow(); return { start.elapsedNow().inWholeMilliseconds } }
        private fun u16le(b: ByteArray) = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8)
        /** Hundredths of a degree; a value above 200 deg C can only be hundredths of a kelvin, so it is converted. */
        internal fun deviceTempCelsius(raw: Int): Double { val v = raw / P.DEVICE_TEMP_DIVISOR; return if (v > 200.0) v - 273.15 else v }
    }
}
