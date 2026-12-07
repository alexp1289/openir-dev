package com.openir.device.thermalmaster

import com.openir.device.ShutterState
import com.openir.diag.LogLock

/**
 * Passive recorder of what the Thermal Master driver sees on the wire, rendered as the `[P3-HARDWARE-VERIFY]` block of the Debug
 * Logs export. It never talks to the camera: the driver hands it values it has already read, so exporting a log can never send a
 * command. Memory is bounded (every list is capped) and all access is locked because the stream, the telemetry poller and the
 * UI thread all touch it. Holds no pixel data.
 */
internal class ThermalMasterDiagnostics(private val clockMs: () -> Long) {
    private val lock = LogLock()
    private val openedAt = clockMs()

    private class Register(val reg: Int, val label: String, val raw: ByteArray?, val decoded: String?)
    private class TelemetrySample(val at: Long, val deviceRaw: Int?, val vtempRaw: Int?)
    private class GainRead(val at: Long, val source: String, val raw: Int?)
    private class ShutterPoll(val at: Long, val raw: Int?, val state: ShutterState?, val source: String)
    private class StatusEvent(val at: Long, val command: String, val busyRetries: Int, val finalStatus: Int?, val outcome: String)
    /** One command transaction exactly as it went over the wire: the 18-byte packet, the status bytes polled after it and the answer. */
    private class Wire(val at: Long, val name: String, val packet: ByteArray, val sendStatus: List<Int>, val response: ByteArray?, val responseResult: Int, val responseStatus: List<Int>)
    private class Cycle(val reason: String) {
        var preShutterAt: Long? = null; var startedAt = 0L; var closedAt: Long? = null; var reopenedAt: Long? = null
        var endedAt: Long? = null; var endReason: String? = null; var heldFrames = 0
    }

    private val registers = LinkedHashMap<Int, Register>()
    private var telemetry: TelemetrySample? = null
    private var telemetryReads = 0
    private val gainReads = ArrayList<GainRead>()
    private val shutterPolls = ArrayList<ShutterPoll>()
    private var shutterPollCount = 0
    private val statusEvents = ArrayList<StatusEvent>()
    private var busyRetries = 0; private var busyTimeouts = 0; private var rejected = 0; private var unreadable = 0
    private val firstWire = LinkedHashMap<String, Wire>()
    private val lastWire = ArrayList<Wire>()
    private val cycles = ArrayList<Cycle>()
    private var open: Cycle? = null
    private var pendingPreShutterAt: Long? = null
    private var infoSlice: ByteArray? = null
    private var infoSliceAt = 0L
    private var infoSliceAtNuc: ByteArray? = null
    private var byteOrder = "unvalidated"
    private var lastDecoded: String? = null
    private class ExtremaPoint(val at: Long, val side: String, val raw: Int, val infoK64: Int)
    private var extremaLowest: ExtremaPoint? = null
    private var extremaHighest: ExtremaPoint? = null
    private val extremaBuckets = HashMap<Int, ExtremaPoint>()
    private var extremaSamples = 0L
    private var prevMax: ExtremaPoint? = null
    private var prevMin: ExtremaPoint? = null
    private var untrustedCount = 0L
    private var untrustedHighest: ExtremaPoint? = null
    private var untrustedLowest: ExtremaPoint? = null
    private val notes = ArrayList<String>()
    private var vtempKn: ByteArray? = null
    private var statusReads: List<String>? = null
    private val skipped = LinkedHashMap<String, String>()

    /** The 12-byte VTEMP calibration answer (0x1010/0x94), kept raw; decoded when the block is rendered. */
    /** Device mode / auto-FFC reads (read-only, once per session). Parameter answers stay raw: their unit is not confirmed. */
    fun onStatusReads(mode: Int?, autoFfc: Int?, params: List<ByteArray?>) = lock.withLock {
        val names = listOf("threshold", "min interval", "max interval")
        statusReads = listOf(
            "Device mode 0x0101/0x82 (0 startup, 1 preview, 2 video out, 3 update, 4 error): " + (mode?.let { "$it = ${ThermalMasterProtocol.deviceModeName(it)}" } ?: "(rejected / unreadable)"),
            "Auto-FFC status 0x1002/0x81 (0 disabled, 1 enabled): " + (autoFfc?.toString() ?: "(rejected / unreadable)"),
        ) + params.mapIndexed { i, p ->
            "Auto-FFC ${names[i]} 0x1002/0x82 idx $i (raw, unit unconfirmed): " + (p?.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } ?: "(rejected / unreadable)")
        }
    }

    fun onSkipped(what: String, why: String) = lock.withLock { skipped[what] = why }

    fun onVtempKn(raw: ByteArray) = lock.withLock { vtempKn = raw.copyOf() }

    private fun now() = clockMs() - openedAt

    // ---- recording (called by the driver; all cheap and non-blocking) ----
    fun onRegister(reg: Int, label: String, raw: ByteArray?, decoded: String?) = lock.withLock { registers[reg] = Register(reg, label, raw?.copyOf(), decoded) }

    fun onTelemetry(deviceRaw: Int?, vtempRaw: Int?) = lock.withLock {
        telemetry = TelemetrySample(now(), deviceRaw, vtempRaw); telemetryReads++
    }

    fun onGainRead(source: String, raw: Int?) = lock.withLock { gainReads.add(GainRead(now(), source, raw)); capList(gainReads, MAX_GAIN_READS) }

    fun onShutterPoll(raw: Int?, state: ShutterState?, source: String) = lock.withLock {
        shutterPollCount++
        shutterPolls.add(ShutterPoll(now(), raw, state, source)); capList(shutterPolls, MAX_SHUTTER_POLLS)
        open?.let { c ->
            if (state == ShutterState.CLOSED && c.closedAt == null) c.closedAt = now()
            if (state == ShutterState.OPEN && c.closedAt != null && c.reopenedAt == null) c.reopenedAt = now()
        }
    }

    /**
     * One command transaction: [packet] (18 bytes), the status bytes read after sending it, and for reads the [response] with its
     * transfer result ([responseResult], -1 when none) and the status bytes read after it. The first transaction of every command
     * is kept for good; the most recent ones are kept in a ring.
     */
    fun onWire(name: String, packet: ByteArray, sendStatus: List<Int>, response: ByteArray?, responseResult: Int, responseStatus: List<Int>) = lock.withLock {
        val w = Wire(now(), name, packet.copyOf(), sendStatus, response?.copyOf(), responseResult, responseStatus)
        if (firstWire.size < MAX_WIRE_COMMANDS) firstWire.putIfAbsent(name, w)
        lastWire.add(w); capList(lastWire, MAX_WIRE_RECENT)
    }

    /** One finished status wait: [busy] polls returned "busy" before [finalStatus] (the raw status byte, null when unreadable). */
    fun onStatus(command: String, busy: Int, finalStatus: Int?, outcome: String) = lock.withLock {
        busyRetries += busy
        when (outcome) { "busy-timeout" -> busyTimeouts++; "error-status" -> rejected++; "unreadable" -> unreadable++ }
        if (busy > 0 || outcome != "done") { statusEvents.add(StatusEvent(now(), command, busy, finalStatus, outcome)); capList(statusEvents, MAX_STATUS_EVENTS) }
    }

    /** The latest info-line bytes of a frame (a copy), the byte order the decoder settled on and what it decoded. */
    /**
     * Matrix-vs-info-line pairs for fitting the LOW-gain raw -> degC mapping (HIGH gain is ignored: there raw == info). Nothing rolls off:
     * the lowest and highest raw seen for the whole session are always kept, plus the first point seen in every [EXTREMA_BUCKET]-count raw
     * step (at most [MAX_EXTREMA_SPREAD] of them are printed, evenly spread over the observed range).
     */
    fun onExtrema(gain: String, maxRaw: Int, maxInfoK64: Int, minRaw: Int, minInfoK64: Int) = lock.withLock {
        if (gain != "LOW") return@withLock
        val t = now()
        extremaSamples++
        val pMax = ExtremaPoint(t, "max", maxRaw, maxInfoK64); val pMin = ExtremaPoint(t, "min", minRaw, minInfoK64)
        for ((p, prev) in listOf(pMax to prevMax, pMin to prevMin)) {
            // A single hot / dead pixel or a one-frame USB glitch must not become a session extreme: a point only counts once the previous
            // frame's same-side point was within EXTREMA_CONFIRM_DELTA counts. Unconfirmed points are only summarised separately.
            if (prev == null || kotlin.math.abs(p.raw - prev.raw) > EXTREMA_CONFIRM_DELTA) {
                untrustedCount++
                if (untrustedHighest.let { it == null || p.raw > it.raw }) untrustedHighest = p
                if (untrustedLowest.let { it == null || p.raw < it.raw }) untrustedLowest = p
                continue
            }
            if (extremaLowest.let { it == null || p.raw < it.raw }) extremaLowest = p
            if (extremaHighest.let { it == null || p.raw > it.raw }) extremaHighest = p
            extremaBuckets.putIfAbsent(p.raw / EXTREMA_BUCKET, p)
        }
        prevMax = pMax; prevMin = pMin
    }

    private fun extremaLines(): List<String> {
        val lo = extremaLowest ?: return listOf("  (none: no confirmed LOW-gain frame with frame-info yet, or positions out of range)")
        val hi = extremaHighest ?: lo
        fun c(k: Int) = k / 64.0 - 273.15
        fun line(tag: String, p: ExtremaPoint) = "  $tag +${fmtMs(p.at)} ${p.side} pixel: matrix raw=${p.raw} (0x${hex16(p.raw)}) info=${p.infoK64} (${c(p.infoK64)} C)"
        val rest = extremaBuckets.entries.sortedBy { it.key }.map { it.value }.filter { it !== lo && it !== hi && it.raw != lo.raw && it.raw != hi.raw }
        val spread = if (rest.size <= MAX_EXTREMA_SPREAD) rest else List(MAX_EXTREMA_SPREAD) { rest[(it * (rest.size - 1) + (MAX_EXTREMA_SPREAD - 1) / 2) / (MAX_EXTREMA_SPREAD - 1)] }.distinct()
        return buildList {
            add("  $extremaSamples LOW-gain samples; raw span ${lo.raw}..${hi.raw}, ${extremaBuckets.size} distinct ${EXTREMA_BUCKET}-count steps")
            add(line("LOWEST ", lo))
            for (p in spread) add(line("spread ", p))
            if (hi.raw != lo.raw) add(line("HIGHEST", hi))
            for ((tag, p) in listOf("single-frame HIGH" to untrustedHighest, "single-frame LOW" to untrustedLowest)) {
                if (p != null && (p.raw > hi.raw || p.raw < lo.raw)) add(line("$tag (not trusted: no neighbouring frame within $EXTREMA_CONFIRM_DELTA counts)", p))
            }
        }
    }

    fun onInfoLine(slice: ByteArray, order: String, decoded: String?) = lock.withLock { infoSlice = slice; infoSliceAt = now(); byteOrder = order; lastDecoded = decoded }

    /** A one-line observation (e.g. a field dropped from polling) shown under the telemetry section. */
    fun onNote(text: String) = lock.withLock { notes.add("+${fmtMs(now())} $text"); capList(notes, MAX_NOTES) }

    fun onPreShutter() = lock.withLock { if (pendingPreShutterAt == null) pendingPreShutterAt = now() }
    fun onPreShutterCleared() = lock.withLock { pendingPreShutterAt = null }

    fun onNucStart(reason: String) = lock.withLock {
        val c = Cycle(reason); c.startedAt = now(); c.preShutterAt = pendingPreShutterAt; pendingPreShutterAt = null
        open = c; cycles.add(c); capList(cycles, MAX_CYCLES); infoSliceAtNuc = infoSlice
    }
    fun onNucHeldFrame() = lock.withLock { open?.let { it.heldFrames++ } }
    fun onNucEnd(reason: String) = lock.withLock { open?.let { it.endedAt = now(); it.endReason = reason }; open = null }

    // ---- rendering ----
    /** The report block: heading first, then plain text lines. Never empty once [onRegister] or any frame was recorded. */
    fun report(vidPid: String, gainLabel: String): List<String> = lock.withLock {
        val out = ArrayList<String>()
        out += HEADING
        out += "Driver: $vidPid, session time ${fmtMs(now())}, current gain $gainLabel"
        out += ""
        out += "-- 1. Identity registers (command 0x0101/0x81, register in argument): raw bytes | decoded text --"
        if (registers.isEmpty()) out += "(no identity register read in this session)"
        for (r in registers.values) {
            out += "reg ${r.reg} (${r.label}): " + (r.raw?.let { "${it.size} B  " + hex(it, it.size) } ?: "(read failed / rejected)") +
                "  |  " + (r.decoded?.let { "\"$it\"" } ?: if (r.raw == null) "(none)" else "(binary data, not text)")
        }
        out += ""
        out += "-- 2. Telemetry (raw and scaled) --"
        val t = telemetry
        if (t == null) out += "(no telemetry poll completed yet)"
        else {
            out += "Last poll at +${fmtMs(t.at)} ($telemetryReads polls this session)"
            out += "Device temp 0x1010/0x91: " + (skipped["Device temp 0x1010/0x91"]?.let { "($it)" } ?: t.deviceRaw?.let { "raw u16=$it (0x${hex16(it)}) -> ${scaledDeviceTemp(it)}" } ?: "(rejected / unreadable)")
            out += "VTEMP 0x010F/0x86 type 0: " + (t.vtempRaw?.let { "raw u16=$it s16=${s16(it)} (0x${hex16(it)})" } ?: "(rejected / unreadable)")
            out += "FPC temp: not read. The vendor library has no FPC read (it logs \"currently unsupported\" for type 1), and a P3 answers a type-1 request with the VTEMP value."
        }
        out += vtempKn?.let { k ->
            fun i32(o: Int) = (k[o].toInt() and 0xFF) or ((k[o + 1].toInt() and 0xFF) shl 8) or ((k[o + 2].toInt() and 0xFF) shl 16) or ((k[o + 3].toInt() and 0xFF) shl 24)
            fun sc(v: Int) = v / ThermalMasterProtocol.VTEMP_KN_SCALE
            "VTEMP K/N 0x1010/0x94 (3 x int32 / ${ThermalMasterProtocol.VTEMP_KN_SCALE.toInt()}): K=${sc(i32(0))} N=${sc(i32(4))} third=${sc(i32(8))} (raw ${hex(k, 12)})"
        } ?: ("VTEMP K/N 0x1010/0x94: " + (skipped["VTEMP K/N 0x1010/0x94"]?.let { "($it)" } ?: "(not read)"))
        out += statusReads ?: listOf("Device mode / auto-FFC reads: (not read)")
        out += "VTEMP has no known degC / mV formula: the vendor app passes the raw count unchanged to its temperature library, so none is shown here."
        for (n in notes) out += "NOTE $n"
        out += "Gain 0x012F/0x81 read-backs (1 = high, 0 = low):"
        if (gainReads.isEmpty()) out += "  (none)"
        for (g in gainReads) out += "  +${fmtMs(g.at)} ${g.source}: " + (g.raw?.let { "$it" + if (it == 0 || it == 1) "" else " (unexpected value)" } ?: "(rejected / unreadable)")
        out += ""
        out += "-- 3. Info line (metadata rows after the pixels) --"
        out += "Byte order: $byteOrder" + (lastDecoded?.let { "; last decoded: $it" } ?: "")
        infoSlice?.let { s -> out += "Latest slice at +${fmtMs(infoSliceAt)}:"; out += fieldBytes(s); out += hexDump(s) } ?: run { out += "(no frame received yet)" }
        infoSliceAtNuc?.let { s -> out += "Slice of the frame that started the most recent NUC hold:"; out += fieldBytes(s) }
        out += "Matrix raw at the camera-reported max / min pixel vs the info line's own value, LOW gain only, session extremes kept (info = u16/64 K; use these pairs to fit the LOW-gain raw -> degC mapping):"
        out += extremaLines()
        out += "Shutter state 0x1002/0x83 polls (0 closed, 1 open, 2 unknown): $shutterPollCount total" +
            if (shutterPollCount > shutterPolls.size) ", last ${shutterPolls.size} shown" else ""
        if (shutterPolls.isEmpty()) out += "  (none)"
        for (p in shutterPolls) out += "  +${fmtMs(p.at)} [${p.source}] " + (p.raw?.let { "raw=$it ${p.state}" } ?: "(rejected / unreadable)")
        out += "NUC cycles observed: ${cycles.size}"
        if (cycles.isEmpty()) out += "  (none)"
        for ((i, c) in cycles.withIndex()) {
            val end = c.endedAt
            out += "  #${i + 1} started +${fmtMs(c.startedAt)} (${c.reason}); " +
                "pre-shutter countdown ${c.preShutterAt?.let { "at +${fmtMs(it)}, ${c.startedAt - it} ms before the hold" } ?: "not seen"}; " +
                "shutter closed ${c.closedAt?.let { "+${it - c.startedAt} ms after start" } ?: "not seen"}; " +
                "shutter reopened ${c.reopenedAt?.let { "+${it - c.startedAt} ms after start" } ?: "not seen"}; " +
                (if (end == null) "still running" else "ended after ${end - c.startedAt} ms (${c.endReason})") + "; ${c.heldFrames} frames held"
        }
        out += ""
        out += "-- 4. Command status polls (0xC1/0x22: 1 busy, 2 = answer ready / 3 = complete are success, anything else = not accepted) --"
        out += "Busy retries: $busyRetries; busy time-outs: $busyTimeouts; unexpected status (not 1/2/3): $rejected; status unreadable: $unreadable"
        if (statusEvents.isEmpty()) out += "  (no busy retry or error status this session)"
        for (e in statusEvents) out += "  +${fmtMs(e.at)} ${e.command}: ${e.outcome}, ${e.busyRetries} busy retries" + (e.finalStatus?.let { ", final status byte 0x${hex2(it)}" } ?: "")
        out += ""
        out += "-- 5. Wire trace: 18-byte command packets (control OUT 0x41/0x20) and raw status / answer bytes (0xC1/0x22, 0xC1/0x21) --"
        out += "First transaction of each command, then the most recent ones. Packet byte 0..1 type, 2 param, 4..5 argument, 12..13 answer length, 16..17 CRC."
        out += "First of each command:"
        if (firstWire.isEmpty()) out += "  (none)"
        for (w in firstWire.values) out += wireLine(w)
        out += "Most recent ${lastWire.size}:"
        for (w in lastWire) out += wireLine(w)
        out
    }

    private fun wireLine(w: Wire): String =
        "  +${fmtMs(w.at)} ${w.name} TX ${hex(w.packet, w.packet.size)} | status after send: ${statusText(w.sendStatus)}" +
            (w.response?.let { r -> " | answer (transfer=${w.responseResult}, ${r.size} B${if (r.size > WIRE_ANSWER_BYTES) ", first $WIRE_ANSWER_BYTES shown" else ""}): ${hex(r, minOf(r.size, WIRE_ANSWER_BYTES))} | status after answer: ${statusText(w.responseStatus)}" } ?: "")

    private fun statusText(s: List<Int>) = if (s.isEmpty()) "(none read)" else s.joinToString(" ") { hex2(it) }

    private fun fieldBytes(s: ByteArray): List<String> = frameTempLines(s) + listOf(
        "  FFC countdown [byte ${ThermalMasterInfoLine.FFC_COUNTDOWN}] = ${hexAt(s, ThermalMasterInfoLine.FFC_COUNTDOWN, 1)}",
        "  Sun-protect flag [byte ${ThermalMasterInfoLine.SUN_PROTECT}] = ${hexAt(s, ThermalMasterInfoLine.SUN_PROTECT, 1)}",
        "  Frame counter [byte ${ThermalMasterInfoLine.FRAME_COUNTER}..${ThermalMasterInfoLine.FRAME_COUNTER + 1}] = ${hexAt(s, ThermalMasterInfoLine.FRAME_COUNTER, 2)}",
        "  Hardware sun-protect flag [byte ${ThermalMasterInfoLine.HARDWARE_SUN_PROTECT}] = ${hexAt(s, ThermalMasterInfoLine.HARDWARE_SUN_PROTECT, 1)}",
    )

    /**
     * The per-frame temperature block of the info line (frame-info enable at byte 140; max at 141 / 143 / 145, min at 147 / 149 / 151:
     * x, y, then u16 / 64 kelvin; little-endian as verified on a P3). Shown so it can be cross-checked against the matrix.
     */
    private fun frameTempLines(s: ByteArray): List<String> {
        if (s.size < 153) return emptyList()
        fun u16(o: Int) = (s[o].toInt() and 0xFF) or ((s[o + 1].toInt() and 0xFF) shl 8)
        fun temp(o: Int) = u16(o).let { raw -> "raw $raw = ${((raw / 64.0 - 273.15) * 100).toInt() / 100.0} C" }
        val enabled = s[140].toInt() != 0
        return listOf(
            "  Frame-info enable [byte 140] = ${hexAt(s, 140, 1)}" + if (enabled) "" else " (disabled: max / min below are not valid)",
            "  Max temp [bytes 141..146]: x=${u16(141) and 0xFFF} y=${u16(143) and 0xFFF} ${temp(145)} (u16/64 K)",
            "  Min temp [bytes 147..152]: x=${u16(147) and 0xFFF} y=${u16(149) and 0xFFF} ${temp(151)} (u16/64 K)",
        )
    }

    private fun hexDump(s: ByteArray): List<String> = (s.indices step 16).map { o -> "  +" + o.toString().padStart(3, '0') + ": " + hex(s, minOf(16, s.size - o), o) }

    private fun hexAt(s: ByteArray, o: Int, n: Int) = if (o + n <= s.size) hex(s, n, o) else "(beyond slice)"
    private fun hex(b: ByteArray, n: Int, from: Int = 0) = (from until from + n).joinToString(" ") { hex2(b[it].toInt() and 0xFF) }
    private fun hex2(v: Int) = v.toString(16).padStart(2, '0')
    private fun hex16(v: Int) = (v and 0xFFFF).toString(16).padStart(4, '0')
    private fun s16(v: Int) = if (v >= 0x8000) v - 0x10000 else v
    private fun scaledDeviceTemp(raw: Int): String = ThermalMasterBulkDriver.deviceTempCelsius(raw).let { "${(it * 100).toInt() / 100.0} C (raw/100, minus 273.15 when above 200)" }
    private fun fmtMs(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')} s"
    private fun <T> capList(l: MutableList<T>, max: Int) { while (l.size > max) l.removeAt(0) }

    companion object {
        const val MAX_GAIN_READS = 20
        const val MAX_SHUTTER_POLLS = 40
        const val MAX_STATUS_EVENTS = 50
        const val MAX_CYCLES = 30
        const val MAX_NOTES = 20
        const val MAX_WIRE_COMMANDS = 40
        const val MAX_WIRE_RECENT = 30
        const val WIRE_ANSWER_BYTES = 32
        /** How much of the info line is kept: through the last decoded flag (byte 138) with room around it. */
        const val SLICE_BYTES = 160
        const val MAX_EXTREMA_SPREAD = 10
        const val EXTREMA_BUCKET = 25
        const val EXTREMA_CONFIRM_DELTA = 50
        const val HEADING = "[P3-HARDWARE-VERIFY]"
    }
}
