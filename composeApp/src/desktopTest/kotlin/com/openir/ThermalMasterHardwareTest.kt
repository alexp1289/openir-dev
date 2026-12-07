package com.openir

import com.openir.device.thermalmaster.FrameFacts
import com.openir.device.thermalmaster.FrameScan
import com.openir.device.thermalmaster.ThermalMasterGainTransition
import com.openir.device.thermalmaster.ThermalMasterStatusTrace
import com.openir.device.CameraConnectionState
import com.openir.device.CameraTelemetry
import com.openir.device.GainMode
import com.openir.device.NucPhase
import com.openir.device.ShutterState
import com.openir.device.ThermalFrame
import com.openir.device.UsbIoException
import com.openir.device.thermalmaster.ThermalMasterProtocol as P
import com.openir.device.thermalmaster.p1.ThermalMasterP1Driver
import com.openir.device.thermalmaster.p1.ThermalMasterP1
import com.openir.device.thermalmaster.p3.ThermalMasterP3
import com.openir.device.thermalmaster.p3.ThermalMasterP3Driver
import com.openir.diag.LogLevel
import com.openir.diag.OpenIrLogger
import kotlinx.coroutines.runBlocking
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Thermal Master P3 hardware behaviour against a scripted camera ([FakeThermalMaster]): identity registers, command status
 * polling, gain sync, telemetry, info-line parsing and the hardware-driven NUC hold. No real waiting: the driver's sleep is a
 * no-op and its clock is advanced by the test (40 ms per frame read, the camera's native period).
 */
class ThermalMasterHardwareTest {
    private val p3 = ThermalMasterP3.profile
    private var now = 0L

    @BeforeTest fun reset() { now = 0L; OpenIrLogger.resetForTest() }

    private fun driver(fake: FakeThermalMaster) = ThermalMasterP3Driver(fake, { now }, { })
    /** The P3 feature set with the (rejected on real hardware) device-temperature and VTEMP K/N reads switched on, to test that mechanism. */
    private fun driverWithDeviceTemp(fake: FakeThermalMaster) = ThermalMasterP3Driver(fake, { now }, { }, ThermalMasterP3Driver.DEFAULT_FEATURES.let {
        com.openir.device.thermalmaster.ThermalMasterFeatures(statusPolling = true, identityRegisters = true, telemetry = true, hardwareNuc = true, statusReads = true, readDeviceTemp = true, readVtempKn = true, gainQuietMs = P.GAIN_QUIET_MS)
    })
    private suspend fun ThermalMasterP3Driver.step(): ThermalFrame? { val f = readFrame(); now += 40; return f }
    private suspend fun ThermalMasterP3Driver.stepUntilFrame(max: Int = 12): ThermalFrame { repeat(max) { step()?.let { return it } }; error("no frame in $max reads") }
    private suspend fun ThermalMasterP3Driver.warmUp(n: Int = 8) { repeat(n) { step() } }
    private fun logs(level: LogLevel? = null) = OpenIrLogger.snapshot().filter { level == null || it.level == level }.map { it.message }

    // ---------------------------------------------------------------- identity

    @Test fun identityRegistersAreSurfacedInDetails() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val det = d.describe(CameraConnectionState.STREAMING)
        assertEquals("P30-1A00800061", det.firmwareVersion)
        assertEquals("P3025043EG090900549", det.serialNumber, "register 7 is the model + serial string")
        val extras = det.extras.toMap()
        assertEquals("P3", extras["Chip ID"]); assertEquals("00.00.02.17", extras["Firmware revision"])
        assertFalse(extras.keys.any { it.contains("Part number") || it.contains("Sensor ID") }, "binary registers 8 / 9 are not shown as text details")
        assertFalse(extras.keys.any { it.contains("register", ignoreCase = true) }, "register 1/2 are labelled by what they are, not 'Model register'")
    }

    @Test fun identityRegisterRequestsUseTheDocumentedLengths() = runBlocking {
        val fake = FakeThermalMaster(p3); driver(fake).open()
        val reads = fake.commandsOf(P.CMD_READ_REGISTER, P.PARAM_READ).associate { (it[4].toInt() and 0xFF) to (it[12].toInt() and 0xFF) }
        assertEquals(30, reads[1]); assertEquals(12, reads[2])
        for (reg in 6..9) assertEquals(64, reads[reg], "register $reg")
    }

    @Test fun nonTextIdentityRegistersLeaveFieldsUnknownInsteadOfShowingNoise() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { registers[6] = "\u0001\u0002"; registers.remove(7) }
        val d = driver(fake); d.open()
        val det = d.describe(CameraConnectionState.STREAMING)
        assertNull(det.firmwareVersion, "falls back to the USB bcdDevice in the manager"); assertNull(det.serialNumber)
    }

    // ---------------------------------------------------------------- status polling

    @Test fun busyStatusIsRetriedUntilDone() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        fake.sentCommands.clear(); fake.statusReads = 0
        fake.statusScript.addAll(listOf(1, 1, 1))
        d.setGain(GainMode.LOW)
        assertEquals(1, fake.commandsOf(P.CMD_GAIN, P.PARAM_GAIN).size, "the command itself is sent once, not re-sent while busy")
        assertTrue(fake.statusReads >= 4, "3 busy polls + done for the set")
        assertEquals(0, fake.gain)
    }

    @Test fun realP3StatusCodesTwoAndThreeAreSuccessAndNeverWarn() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.setGain(GainMode.LOW); now += P.GAIN_QUIET_MS; d.triggerShutter(); d.readTelemetry()
        assertTrue(logs(LogLevel.WARN).isEmpty() && logs(LogLevel.ERROR).isEmpty(), "status 2 (answer ready) and 3 (complete) are normal: ${logs(LogLevel.WARN)}")
        assertEquals("P30-1A00800061", d.describe(CameraConnectionState.STREAMING).firmwareVersion, "identity reads answered with status 2 / 3 are used")
        assertNotNull(d.readTelemetry())
        Unit
    }

    @Test fun anUnacceptedGainCommandIsWarnedAboutButNeverFailsStartup() = runBlocking {
        val fake = FakeThermalMaster(p3); fake.rejected += (P.CMD_GAIN shl 8) or P.PARAM_GAIN; val d = driver(fake); d.open()
        d.setGain(GainMode.LOW) // must not throw: video must keep working
        assertTrue(logs(LogLevel.WARN).any { it.contains("unexpected status 0x00") && it.contains("0x012f/0x41") }, logs(LogLevel.WARN).toString())
        assertTrue(logs(LogLevel.ERROR).isEmpty(), "no error report for a command the camera did not confirm")
        assertNotNull(d.stepUntilFrame())
        Unit
    }

    @Test fun unexpectedStatusBytesAreWarnedAndTolerated() = runBlocking {
        for (code in listOf(0, 0xFF)) {
            OpenIrLogger.resetForTest()
            val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
            fake.statusScript.addFirst(code)
            d.triggerShutter()
            assertTrue(logs(LogLevel.WARN).any { it.contains("unexpected status 0x" + code.toString(16).padStart(2, '0')) }, "status $code")
        }
    }

    @Test fun anUnconfirmedAnswerIsNeverTakenForAReading() = runBlocking {
        val fake = FakeThermalMaster(p3); fake.rejected += (P.CMD_GAIN shl 8) or P.PARAM_READ; val d = driver(fake); d.open()
        assertNull(d.describe(CameraConnectionState.STREAMING).extras.toMap()["Gain at connect"], "all-zero answer to an unconfirmed read must not become LOW gain")
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain)
    }

    @Test fun cameraStuckBusyTimesOutAndWarnsButTheCommandStillGoesThrough() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        repeat(P.STATUS_MAX_BUSY_POLLS + 5) { fake.statusScript.add(1) }
        d.triggerShutter()
        assertEquals(1, fake.shutterTriggers)
        assertTrue(logs(LogLevel.WARN).any { it.contains("still reports busy") })
    }

    @Test fun p1KeepsTheLegacyStatusBehaviour() = runBlocking {
        assertFalse(ThermalMasterP1.profile.capabilities.telemetry); assertFalse(ThermalMasterP1.profile.capabilities.hardwareNucState)
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake)
        fake.statusScript.addFirst(0)                  // would be unexpected for the P3, but the P1 never interpreted it
        d.triggerShutter()
        assertEquals(1, fake.statusReads, "exactly one status read per command, result ignored")
        assertNull(d.readTelemetry())
        assertEquals(NucPhase.IDLE, d.nucPhase)
    }

    // ---------------------------------------------------------------- gain sync

    @Test fun gainIsReadAtConnectAndFramesCarryIt() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { gain = 0 }; val d = driver(fake); d.open()
        assertEquals("Low Gain", d.describe(CameraConnectionState.STREAMING).extras.toMap()["Gain at connect"])
        assertEquals(GainMode.LOW, d.stepUntilFrame().gain)
    }

    private suspend fun ThermalMasterP1Driver.frame(): ThermalFrame { repeat(12) { readFrame()?.let { return it } }; error("no frame in 12 reads") }

    @Test fun cameraWithoutAQuietWindowVerifiesTheGainByReadBack() = runBlocking {
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake); d.open()
        val readsBefore = fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size
        d.setGain(GainMode.LOW)
        assertEquals(readsBefore + 1, fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size, "one read-back after the set")
        assertEquals(GainMode.LOW, d.frame().gain)
    }

    @Test fun gainMismatchWithoutAQuietWindowKeepsTheCamerasTruthAndWarns() = runBlocking {
        val fake = FakeThermalMaster(ThermalMasterP1.profile).apply { ignoreGainSet = true }; val d = ThermalMasterP1Driver(fake); d.open()
        d.setGain(GainMode.LOW)
        assertEquals(2, fake.commandsOf(P.CMD_GAIN, P.PARAM_GAIN).size, "one retry")
        assertEquals(GainMode.HIGH, d.frame().gain, "frames carry the gain the camera really uses")
        assertTrue(logs(LogLevel.WARN).any { it.contains("read-back mismatch") })
    }

    @Test fun commandBytesForTheNewReads() {
        fun cmd(c: ByteArray) = Triple(((c[0].toInt() and 0xFF) shl 8) or (c[1].toInt() and 0xFF), c[2].toInt() and 0xFF, c[12].toInt() and 0xFF)
        assertEquals(Triple(0x1010, 0x91, 2), cmd(P.readDeviceTemp()))
        assertEquals(Triple(0x010F, 0x86, 2), cmd(P.readRealtime(0))); assertEquals(1, P.readRealtime(1)[4].toInt())
        assertEquals(Triple(0x1002, 0x83, 1), cmd(P.readShutterState()))
        assertEquals(Triple(0x012F, 0x81, 1), cmd(P.readGain()))
    }

    // ---------------------------------------------------------------- telemetry

    @Test fun telemetryReportsTemperaturesAndShutterState() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driverWithDeviceTemp(fake); d.open()
        val t = assertNotNull(d.readTelemetry())
        assertEquals(27.5, assertNotNull(t.deviceTempC), 1e-9)
        assertEquals(3100, t.sensorTempRaw); assertNull(t.fpcTempRaw, "the vendor library has no FPC read, so it is not polled"); assertEquals(ShutterState.OPEN, t.shutter)
        assertEquals(listOf("Device temperature", "Sensor VTEMP (raw counts)", "Shutter"), t.rows().map { it.first })
        assertTrue(fake.commandsOf(P.CMD_REALTIME, P.PARAM_REALTIME).all { it[4].toInt() == P.REALTIME_SENSOR_VTEMP }, "only the VTEMP request is ever sent")
        assertEquals("27.5 °C", t.rows().first().second)
    }

    @Test fun deviceTemperatureInKelvinHundredthsIsConverted() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { deviceTempRaw = 29915 }; val d = driverWithDeviceTemp(fake); d.open()
        assertEquals(26.0, assertNotNull(d.readTelemetry()?.deviceTempC), 1e-6)
    }

    @Test fun rejectedTelemetryFieldIsOmittedNotFaked() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driverWithDeviceTemp(fake); d.open()
        fake.rejected += (P.CMD_REALTIME shl 8) or P.PARAM_REALTIME
        val t = assertNotNull(d.readTelemetry())
        assertNull(t.sensorTempRaw); assertNotNull(t.deviceTempC)
        assertTrue(t.rows().none { it.first.contains("VTEMP") })
        fake.rejected += (P.CMD_SYSTEM shl 8) or P.PARAM_DEVICE_TEMP; fake.rejected += (P.CMD_FFC shl 8) or P.PARAM_SHUTTER_STATE
        assertNull(d.readTelemetry(), "nothing readable means no telemetry at all")
    }

    @Test fun sunProtectFlagsComeFromTheInfoLineAndProduceWarnings() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { sunProtect = true; hardwareSunProtect = true }; val d = driver(fake); d.open()
        d.warmUp()
        val hw = assertNotNull(d.stepUntilFrame().hardware)
        assertTrue(hw.sunProtect && hw.hardwareSunProtect)
        val t = CameraTelemetry(deviceTempC = 30.0, sunProtect = hw.sunProtect, hardwareSunProtect = hw.hardwareSunProtect)
        assertEquals(2, t.warnings().size); assertTrue(t.hasAnySunProtect)
        assertTrue(CameraTelemetry(deviceTempC = 30.0).warnings().isEmpty())
    }

    // ---------------------------------------------------------------- info line

    @Test fun statusReadsAreReadOnceAndShownInTheExport() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { deviceMode = 1; autoFfcEnabled = 1 }; val d = driver(fake); d.open()
        d.readTelemetry(); d.readTelemetry()
        val b = d.block()
        assertTrue(b.contains("Device mode 0x0101/0x82") && b.contains("1 = preview"), b)
        assertTrue(b.contains("Auto-FFC status 0x1002/0x81") && b.contains("): 1"), b)
        assertTrue(b.contains("Auto-FFC threshold") && b.contains("05 00 00 00") && b.contains("Auto-FFC max interval") && b.contains("2c 01 00 00"), b)
        assertEquals(1, fake.sentCommands.count { it.size > 3 && (it[2].toInt() and 0xFF) == P.PARAM_DEVICE_MODE && it[1].toInt() == 0x01 && it[0].toInt() == 0x01 }, "read once per session")
    }

    @Test fun statusReadsNeverRunDuringTheGainQuietWindow() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.setGain(GainMode.LOW)
        d.readTelemetry()
        assertTrue(fake.sentCommands.none { it.size > 3 && (it[2].toInt() and 0xFF) == P.PARAM_AUTO_FFC_STATUS && it[0].toInt() == 0x10 })
    }

    @Test fun statusTraceReportsCountdownMovesSunProtectAndStalls() {
        var t = 0L
        val trace = ThermalMasterStatusTrace({ t }, heartbeatMs = 1_000)
        fun hw(counter: Int, countdown: Int, sun: Boolean = false) = com.openir.device.FrameHardwareStatus(frameCounter = counter, ffcCountdown = countdown, sunProtect = sun)
        fun facts(spread: Int, hash: Int, cnt1: Int = 0, shutter: Int? = null, vtemp: Int? = null) = FrameFacts(hash, 15000, 15000 + spread, 15000 + spread / 2, cnt1, cnt1 * 40 % 2048, shutter, vtemp)
        assertTrue(trace.observe(hw(1, 30)).any { it.message.contains("first reading: 30") })
        t += 1000; val e = trace.observe(hw(2, 29, sun = true)).map { it.message }
        assertTrue(e.any { it.contains("30 -> 29") && it.contains("after 1000 ms") }, e.toString())
        assertTrue(e.any { it.contains("Sun-protect flag") && it.contains("SET") }, e.toString())
        assertTrue(e.any { it.contains("heartbeat") }, e.toString())
        assertTrue(trace.observe(hw(3, 40), facts(500, 1, cnt1 = 10, shutter = 1, vtemp = 8600)).any { it.message.contains("INCREASED") })
        var stalled = false
        for (k in 0 until 6) {
            t += 40
            if (trace.observe(hw(3, 40), facts(if (k < 4) 30 else 500, hash = 7, cnt1 = 11 + k, vtemp = 8590)).any { it.message.contains("standing still") }) stalled = true
            if (k == 2) { assertTrue(trace.stalling); trace.onShutterSample(0) }
            if (k == 4) trace.onShutterSample(1)
        }
        assertTrue(stalled, "a standing counter is reported once")
        val end = trace.observe(hw(4, 40), facts(500, 8, cnt1 = 17)).map { it.message }
        val line = end.single { it.contains("stall #1 ended") }
        assertTrue(line.contains("6 frames") && line.contains("identical to the previous frame in 5 of 6"), line)
        assertTrue(line.contains("raw spread (max-min) 30..500, 4 frames flat"), line)
        assertTrue(line.contains("marker cnt1 10 -> 16") && line.contains("advanced 6"), line)
        assertTrue(line.contains("shutter timeline") && line.contains(":0") && line.contains(":1"), line)
        assertTrue(line.contains("VTEMP raw=8590"), line)
        assertTrue(line.contains("since the previous stall began: n/a (first)"), line)
        assertTrue(trace.observe(null).any { it.message.contains("lost validation") })
    }

    @Test fun frameScanReportsStatisticsAndFingerprint() {
        val buf = ByteArray(2 * 700)
        fun put(i: Int, v: Int) { buf[2 * i] = v.toByte(); buf[2 * i + 1] = (v shr 8).toByte() }
        for (i in 0 until 700) put(i, 15000 + i)
        val a = FrameScan.scan(buf, 0, 700, 5, 80, 1, 8600, false)
        assertEquals(15000, a.min); assertEquals(15699, a.max); assertEquals(15349, a.mean); assertEquals(699, a.spread)
        assertEquals(a.hash, FrameScan.scan(buf, 0, 700, 6, 120, 0, null, true).hash, "same pixels, same fingerprint")
        put(7, 1); assertTrue(a.hash != FrameScan.scan(buf, 0, 700, 5, 80, 1, 8600, false).hash)
    }

    @Test fun gainTransitionReportsHowLongTheOldScaleLasted() {
        var t = 0L
        val w = ThermalMasterGainTransition({ t })
        w.onCommand("HIGH", 15350)
        var msg: String? = null
        for (k in 1..30) { t += 40; val m = w.observe(if (k < 12) 15350 + k else 19200, 100L + k); if (m != null) { msg = m; break } }
        assertNotNull(msg); assertTrue(msg.contains("stepped (mean 15350 -> 19200") && msg.contains("11 frames") && msg.contains("480 ms"), msg)
        assertNull(w.observe(19200, 200), "reported once")
        w.onCommand("LOW", 19200)
        var none: String? = null
        for (k in 1..300) { t += 40; w.observe(19200, 300L + k)?.let { none = it; return@let } ; if (none != null) break }
        assertTrue(none!!.contains("no raw-scale step"), none)
    }

    @Test fun driverLogsTheGainTransitionStepAndHowManyFramesCarriedTheOldScale() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { gainStepRaw = 3500; gainStepLagFrames = 10 }; val d = driver(fake); d.open(); d.warmUp(20)
        d.setGain(GainMode.LOW)
        repeat(30) { d.step() }
        val l = logs().firstOrNull { it.contains("Gain transition to LOW: raw scale stepped") }
        assertNotNull(l, logs().filter { it.contains("transition") }.toString()); assertTrue(l.contains("-3500 counts"), l)
    }

    @Test fun framesKeepThePreviousGainLabelUntilTheNewScaleArrives() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { gainStepRaw = 3500; gainStepLagFrames = 20 }; val d = driver(fake); d.open(); d.warmUp(20)
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain)
        d.setGain(GainMode.LOW)
        val labels = ArrayList<GainMode>()
        repeat(40) { d.step()?.let { labels.add(it.gain) } }
        val firstLow = labels.indexOf(GainMode.LOW)
        assertTrue(firstLow in 10..30, "the new label appears with the new raw scale, not at the command: $firstLow of ${labels.size}")
        assertTrue(labels.take(firstLow).all { it == GainMode.HIGH }, "repeated old-scale frames keep the old label")
        assertTrue(labels.drop(firstLow).all { it == GainMode.LOW })
        assertEquals(GainMode.LOW, d.reportedGain, "the driver itself already reports the requested gain")
    }

    @Test fun anAutomaticShutterRepeatDoesNotEndAGainFreezeEarly() {
        var t = 0L
        val w = ThermalMasterGainTransition({ t })
        w.onCommand("LOW", 15000)
        // a 19-frame repeat (an automatic shutter cycle) followed by a different frame with the same scale must not settle the transition
        var msg: String? = null
        for (k in 1..19) { t += 40; msg = msg ?: w.observe(15000, k.toLong(), hash = 7) }
        t += 40; msg = msg ?: w.observe(15001, 20, hash = 8)
        assertNull(msg); assertTrue(w.running)
        // the 44-frame gain freeze followed by the new scale does
        w.onCommand("HIGH", 15000)
        for (k in 1..44) { t += 40; assertNull(w.observe(15000, 100L + k, hash = 9)) }
        t += 40; assertNotNull(w.observe(15001, 200, hash = 10)); assertFalse(w.running)
    }

    @Test fun nucHoldLogsWhetherTheShutterWasEverSeenClosed() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp(20)
        d.triggerShutter(); repeat(30) { d.step() }
        val start = logs().first { it.startsWith("NUC hold started") }
        assertTrue(start.contains("last control transfer") && start.contains("counter stall running=") && start.contains("last stall ended") && start.contains("latest resync packet"), start)
        assertTrue(logs().first { it.startsWith("NUC hold ended") }.contains("shutter seen closed="), logs().toString())
    }

    @Test fun aSceneWithoutAnyScaleStepFallsBackToTheNewLabelAfterTheWindow() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp(20)
        d.setGain(GainMode.LOW)
        repeat(30) { d.step() }
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain, "still inside the 4 s window")
        now += 4_200
        assertEquals(GainMode.LOW, d.stepUntilFrame(20).gain)
        assertTrue(logs().any { it.contains("no raw-scale step") })
    }

    @Test fun stallShutterPollingFollowsAStallAndSkipsEverythingElse() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { counterStall = 60..90; autoShutterCycle = false; shutterScript.clear() }; val d = driver(fake); d.open()
        repeat(55) { d.step() }
        val before = fake.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size
        fake.shutterScript.addAll(listOf(0, 0, 0, 1, 1, 1, 1, 1))
        repeat(60) { d.step() }
        val polls = fake.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size - before
        assertTrue(polls in 2..40, "polled during the stall only (100 ms cadence at 40 ms per frame), got $polls")
        val line = logs().first { it.contains("stall #1 ended") }
        assertTrue(line.contains("shutter timeline"), line)
    }

    @Test fun noStallPollingWithoutAStallOrOutsideTheFeature() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); repeat(80) { d.step() }
        assertEquals(0, fake.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size, "no shutter poll without a stall or a hold")
        val off = FakeThermalMaster(p3).apply { counterStall = 20..50 }
        val d2 = ThermalMasterP3Driver(off, { now }, { }, com.openir.device.thermalmaster.ThermalMasterFeatures(statusPolling = true, telemetry = true, hardwareNuc = true, stallShutterPolling = false)); d2.open(); repeat(80) { d2.step() }
        assertEquals(0, off.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size)
    }

    @Test fun diagnosticsLogGainReadBacksStatusReadsAndSceneProbe() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { gain = 0 }; val d = driver(fake); d.open(); d.readTelemetry(); d.warmUp()
        val l = logs()
        assertTrue(l.any { it.contains("Gain read-back (at connect): LOW (raw 0)") || it.contains("Gain read-back (at connect): camera reports LOW") }, l.toString())
        assertTrue(l.any { it.contains("Status read auto-FFC parameter 2") && it.contains("int32 LE=300") }, l.toString())
        assertTrue(l.any { it.contains("Telemetry poll #1") && it.contains("deviceTemp not polled") && it.contains("VTEMP raw=3100") }, l.toString())
        assertTrue(l.any { it.contains("Scene probe: gain=") && it.contains("p50=") && it.contains("centre5x5=") }, l.toString())
        assertTrue(l.any { it.contains("FFC countdown first reading") }, l.toString())
    }

    @Test fun p3NeverSendsTheRejectedDeviceTempAndVtempKnCommands() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        repeat(3) { d.readTelemetry() }
        assertTrue(fake.sentCommands.none { it[0].toInt() == 0x10 && it[1].toInt() == 0x10 }, "no 0x1010 command (device temp 0x91, VTEMP K/N 0x94) may be sent")
        val t = assertNotNull(d.readTelemetry()); assertNull(t.deviceTempC); assertEquals(3100, t.sensorTempRaw)
        val b = d.block()
        assertTrue(b.contains("Device temp 0x1010/0x91: (not polled") && b.contains("VTEMP K/N 0x1010/0x94: (not read: this camera answers it with command status 0x04"), b)
        assertTrue(logs(LogLevel.WARN).none { it.contains("no longer polled") }, "no startup error-status noise")
    }

    @Test fun legacyFeatureSetStillPollsDeviceTemp() = runBlocking {
        val fake = FakeThermalMaster(p3)
        val d = driverWithDeviceTemp(fake); d.open(); assertEquals(27.5, assertNotNull(d.readTelemetry()?.deviceTempC), 1e-6)
    }

    @Test fun counterStallDoesNotDropInfoLineValidationAndIsReported() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { counterStall = 60..90; countdown = { 0 } }; val d = driver(fake); d.open()
        var withHardware = 0; var without = 0
        repeat(140) { val f = d.step(); if (f != null) { if (f.hardware != null) withHardware++ else without++ } }
        assertTrue(logs(LogLevel.WARN).none { it.contains("lost validation") }, logs().filter { it.contains("validation") || it.contains("stall") }.toString())
        assertTrue(logs().any { it.contains("Frame-counter stall #1 ended: 31 frames") && it.contains("pixel data identical") }, logs().filter { it.contains("stall") }.toString())
        assertTrue(without < 10, "validated almost all frames, not $without unvalidated")
    }

    @Test fun counterThatStandsStillForeverIsEventuallyNotTrusted() {
        val line = com.openir.device.thermalmaster.ThermalMasterInfoLine()
        val buf = ByteArray(200)
        fun frame(counter: Int) { buf[128] = counter.toByte(); buf[129] = (counter shr 8).toByte() }
        for (c in 1..8) { frame(c); line.decode(buf, 0) }
        assertTrue(line.validated)
        frame(8); repeat(com.openir.device.thermalmaster.ThermalMasterInfoLine.MAX_STALL_FRAMES - 1) { line.decode(buf, 0) }
        assertTrue(line.validated, "a long stall alone is still tolerated")
        line.decode(buf, 0); line.decode(buf, 0)
        assertTrue(!line.validated)
    }

    @Test fun implausibleCounterJumpsStillInvalidateTheLayout() {
        val line = com.openir.device.thermalmaster.ThermalMasterInfoLine()
        val buf = ByteArray(200)
        fun frame(counter: Int) { buf[128] = counter.toByte(); buf[129] = (counter shr 8).toByte() }
        for (c in 1..8) { frame(c); line.decode(buf, 0) }
        assertTrue(line.validated)
        var c = 8; repeat(6) { c += 100; frame(c); line.decode(buf, 0) }
        assertTrue(!line.validated)
    }

    @Test fun rangeWatchReportsOneEpisodeInsteadOfASpamOfWarnings() {
        val w = com.openir.device.RangeWatch(slackC = 5.0, summaryMs = 60_000)
        val first = w.observe("LOW", 0.0..550.0, -18.0, 10.0, 0)
        assertEquals(1, first.size); assertTrue(first[0].contains("outside the declared LOW range"), first.toString())
        for (t in 1..100) assertTrue(w.observe("LOW", 0.0..550.0, -17.0, 9.0, t * 2_000L).size <= 1)
        val inside = w.observe("LOW", 0.0..550.0, 8.0, 30.0, 201_000)
        assertTrue(inside.isEmpty(), "still settling")
        val ended = w.observe("LOW", 0.0..550.0, 8.0, 30.0, 203_100)
        assertTrue(ended.single().contains("episode ended") && ended.single().contains("-18..10") && ended.single().contains(" s, extremes"), ended.toString())
        assertTrue(w.observe("LOW", 0.0..550.0, 8.0, 30.0, 204_000).isEmpty())
        // a gain change closes the running episode
        w.observe("HIGH", -20.0..150.0, -41.0, -25.0, 300_000)
        val changed = w.observe("LOW", 0.0..550.0, 8.0, 30.0, 301_000)
        assertTrue(changed.single().contains("gain changed"), changed.toString())
    }

    @Test fun rangeWatchMergesEdgeFlickerIntoOneEpisode() {
        val w = com.openir.device.RangeWatch(slackC = 0.0, summaryMs = 60_000)
        var lines = 0; var t = 0L
        repeat(200) { k -> t += 40; lines += w.observe("HIGH", -20.0..150.0, if (k % 3 == 0) -25.0 else -15.0, 5.0, t).size }
        assertEquals(1, lines, "one start line, no flapping end/start pairs")
        t += 1_000
        assertTrue(w.observe("HIGH", -20.0..150.0, -10.0, 5.0, t).isEmpty()); t += 2_100
        assertTrue(w.observe("HIGH", -20.0..150.0, -10.0, 5.0, t).single().contains("episode ended"))
    }

    @Test fun commandsAreReadOnly() {
        // every status read builder uses a read parameter (0x8x); none can carry a write parameter
        for (c in listOf(P.readDeviceMode(), P.readAutoFfcStatus(), P.readAutoFfcParam(0, P.AUTO_FFC_VALUE), P.readAutoFfcParam(2, P.AUTO_FFC_LIMITS))) {
            assertTrue((c[2].toInt() and 0xF0) == 0x80, "read parameter")
            assertEquals(P.COMMAND_SIZE, c.size)
        }
        assertEquals(0x0201, (P.readAutoFfcParam(1, P.AUTO_FFC_LIMITS)[5].toInt() shl 8) or P.readAutoFfcParam(1, P.AUTO_FFC_LIMITS)[4].toInt())
    }

    @Test fun deviceModeNamesCoverTheKnownValues() {
        assertEquals("preview", P.deviceModeName(1)); assertEquals("device error", P.deviceModeName(4)); assertEquals("unknown (9)", P.deviceModeName(9))
    }

    @Test fun infoLineIsOnlyTrustedAfterTheCounterValidatesIt() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val results = (1..10).map { d.step() }.filterNotNull()
        assertNull(results.first().hardware, "no status on the first frame: nothing validated yet")
        val validated = results.mapNotNull { it.hardware }
        assertTrue(validated.isNotEmpty(), "validated after a few consecutive counter steps")
        assertEquals(validated.map { it.frameCounter!! }.sorted(), validated.map { it.frameCounter!! }, "counter rises with every frame")
    }

    @Test fun bigEndianInfoLineIsDetected() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { counterBigEndian = true; countdown = { 200 } }; val d = driver(fake); d.open()
        d.warmUp()
        val hw = assertNotNull(d.stepUntilFrame().hardware)
        assertEquals(200, hw.ffcCountdown); assertTrue(hw.frameCounter!! > 0)
    }

    @Test fun frozenCounterNeverValidatesAndStreamingStillWorks() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { frozenCounter = true }; val d = driver(fake); d.open()
        val frames = (1..15).map { d.step() }.filterNotNull()
        assertTrue(frames.size >= 12)
        assertTrue(frames.all { it.hardware == null }, "an unvalidated layout reports nothing instead of guessing")
        assertEquals(NucPhase.IDLE, d.nucPhase)
    }

    @Test fun countdownNearZeroIsImminentButParkedAtZeroIsNot() = runBlocking {
        var value = 50
        val fake = FakeThermalMaster(p3).apply { countdown = { value } }; val d = driver(fake); d.open()
        d.warmUp()
        assertEquals(NucPhase.IDLE, assertNotNull(d.stepUntilFrame().hardware).nucPhase)
        value = 1
        assertEquals(NucPhase.IMMINENT, assertNotNull(d.stepUntilFrame().hardware).nucPhase)
        assertEquals(NucPhase.IMMINENT, d.nucPhase)
        value = 0
        // a camera whose countdown sits at 0 has no cycle scheduled: no permanent badge
        val parked = FakeThermalMaster(p3).apply { countdown = { 0 } }; val d2 = driver(parked); d2.open(); d2.warmUp()
        assertEquals(NucPhase.IDLE, assertNotNull(d2.stepUntilFrame().hardware).nucPhase)
    }

    // ---------------------------------------------------------------- hardware-driven NUC hold

    @Test fun userShutterHoldsFramesUntilTheCameraReportsTheShutterOpen() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        fake.autoShutterCycle = false
        d.triggerShutter()
        fake.shutterScript.addAll(listOf(0, 0, 1))
        assertNull(d.step(), "held: shutter closed"); assertEquals(NucPhase.RUNNING, d.nucPhase)
        assertNull(d.step(), "held: still closed"); assertEquals(NucPhase.RUNNING, d.nucPhase)
        assertNotNull(d.step(), "shutter open again: genuine frame resumes immediately"); assertEquals(NucPhase.IDLE, d.nucPhase)
        assertTrue(logs().any { it.contains("NUC hold started: user requested") }); assertTrue(logs().any { it.contains("NUC hold ended: shutter reported open") })
    }

    @Test fun holdEndsWithTheShutterNotAtAFixedHalfSecond() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        fake.autoShutterCycle = false
        d.triggerShutter()
        // A slow shutter: closed for 30 polls (1.2 s), far longer than the old fixed 500 ms.
        repeat(30) { fake.shutterScript.add(0) }; fake.shutterScript.add(1)
        var held = 0
        while (d.step() == null) held++
        assertTrue(held >= 30, "held $held frames: follows the camera, not a timer")
    }

    @Test fun neverReleasesBeforeTheShutterWasSeenClosedUnlessTheNominalTimeHasPassed() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        fake.autoShutterCycle = false
        d.triggerShutter()
        // The command was just sent and the first poll still says "open": that is not the end of the cycle.
        fake.shutterScript.addAll(listOf(1, 1, 0, 0, 1))
        var held = 0
        while (d.step() == null) held++
        assertTrue(held >= 4, "held $held frames")
    }

    @Test fun countdownElapsingStartsAHoldWithoutAnyUserAction() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { countdown = { i -> if (i < 12) 50 else if (i == 12) 1 else 0 } }; val d = driver(fake); d.open()
        fake.shutterScript.addAll(listOf(0, 0, 1))
        var sawRunning = false; var frames = 0; var nulls = 0
        repeat(24) { val f = d.step(); if (f == null) nulls++ else frames++; if (d.nucPhase == NucPhase.RUNNING) sawRunning = true }
        assertTrue(sawRunning, "the camera's own countdown reaching zero is treated as the start of a cycle")
        assertTrue(logs().any { it.contains("camera countdown elapsed") })
        assertEquals(NucPhase.IDLE, d.nucPhase); assertTrue(frames > 10)
    }

    @Test fun partialFrameAfterStreamingStartsAHoldButTheStartUpFlushDoesNot() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        d.step(); d.step()
        assertTrue(logs().none { it.contains("NUC hold started") }, "the partial data left by the start-up flush must not look like a shutter cycle")
        d.warmUp()
        fake.injectPartialFrame(); fake.shutterScript.addAll(listOf(0, 1))
        assertNull(d.step()); assertEquals(NucPhase.RUNNING, d.nucPhase)
        assertNotNull(d.stepUntilFrame())
        assertTrue(logs().any { it.contains("partial frame after shutter movement") })
    }

    @Test fun unreadableShutterStateFallsBackToTheNominalHold() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        fake.autoShutterCycle = false
        fake.rejected += (P.CMD_FFC shl 8) or P.PARAM_SHUTTER_STATE
        d.triggerShutter()
        var held = 0
        while (d.step() == null) held++
        assertTrue(held in 10..16, "fell back to about ${P.NUC_HOLD_MS} ms (${held * 40} ms)")
        assertTrue(logs().any { it.contains("nominal hold") })
    }

    @Test fun aShutterStuckClosedIsReleasedBySafetyTimeout() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { shutterOpen = false }; val d = driver(fake); d.open(); d.warmUp()
        fake.autoShutterCycle = false
        d.triggerShutter()
        val start = now
        while (d.step() == null) assertTrue(now - start < 3_000, "the hold must always end")
        assertTrue(now - start >= P.NUC_HOLD_TIMEOUT_MS - 40)
        assertTrue(logs().any { it.contains("safety timeout") })
        assertEquals(NucPhase.IDLE, d.nucPhase)
    }

    @Test fun holdDoesNotRetriggerRightAfterItEnds() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { countdown = { i -> if (i < 12) 50 else if (i == 12) 1 else if (i == 13) 0 else 90 } }; val d = driver(fake); d.open()
        fake.shutterScript.addAll(listOf(0, 1))
        repeat(40) { d.step() }
        assertEquals(1, logs().count { it.contains("NUC hold started") }, "one cycle, one hold")
    }

    // ---------------------------------------------------------------- [P3-HARDWARE-VERIFY] diagnostic block

    private fun ThermalMasterP3Driver.block() = diagnosticReport().joinToString("\n")
    private fun hexOf(text: String, length: Int) = (text.encodeToByteArray() + ByteArray(length - text.length)).joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test fun blockStartsWithItsHeadingAndShowsRawAndDecodedIdentityRegisters() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val lines = d.diagnosticReport()
        assertEquals("[P3-HARDWARE-VERIFY]", lines.first())
        val b = d.block()
        assertTrue(b.contains("reg 1 (Chip ID): 30 B  ${hexOf("P3", 30)}  |  \"P3\""), b)
        assertTrue(b.contains("reg 2 (Firmware revision): 12 B  ${hexOf("00.00.02.17", 12)}  |  \"00.00.02.17\""), b)
        assertTrue(b.contains("reg 6 (Firmware version): 64 B  ${hexOf("P30-1A00800061", 64)}  |  \"P30-1A00800061\""), b)
        assertTrue(b.contains("reg 7 (Model / serial number string): 64 B") && b.contains("\"P3025043EG090900549\""), b)
        assertTrue(b.contains("reg 8 (Binary table (calibration)): 64 B  a5 35 00 00 a5 01") && b.contains("(binary data, not text)"), b)
        assertTrue(b.contains("reg 9 (Binary table (sensor)): 64 B  00 00 42 00 a5 35"), b)
    }

    @Test fun nonTextRegistersAreShownAsRawBytesWithNoDecodedText() = runBlocking {
        val fake = FakeThermalMaster(p3); fake.registers[0x07] = "\u0001\u0002"
        val d = driver(fake); d.open()
        val b = d.block()
        assertTrue(b.contains("reg 7 (Model / serial number string): 64 B  01 02") && b.contains("(binary data, not text)"), b)
        assertNull(d.describe(CameraConnectionState.STREAMING).serialNumber)
    }

    @Test fun identityIsStillReadWhenTheCameraDoesNotConfirmTheCommand() = runBlocking {
        val fake = FakeThermalMaster(p3); fake.rejected += (P.CMD_READ_REGISTER shl 8) or P.PARAM_READ
        val d = driver(fake); d.open()
        assertEquals("P30-1A00800061", d.describe(CameraConnectionState.STREAMING).firmwareVersion, "text answers validate themselves")
        assertTrue(d.block().contains("status after send: 00"), d.block())
    }

    @Test fun wireTraceShowsTheExactPacketsAndStatusBytes() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.setGain(GainMode.LOW)
        val b = d.block()
        fun hex(a: ByteArray) = a.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        assertTrue(b.contains("-- 5. Wire trace"), b)
        val first = b.lines().first { it.contains("0x0101/0x81 TX ${hex(P.readRegister(1, 30))}") }
        assertTrue(first.contains("status after send: 02") && first.contains("status after answer: 03") && first.contains("answer (transfer=30, 30 B)"), first)
        val set = b.lines().first { it.contains("0x012f/0x41 TX ${hex(P.setGain(false))}") }
        assertTrue(set.contains("status after send: 03") && !set.contains("answer"), "a write has no answer\n$set")
        assertEquals(18, P.readRegister(1, 30).size)
    }

    @Test fun telemetryIsShownRawAndScaledAfterAPoll() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { vtempRaw = 0xFFF6 }; val d = driverWithDeviceTemp(fake); d.open()
        assertTrue(d.block().contains("(no telemetry poll completed yet)"))
        d.readTelemetry()
        val b = d.block()
        assertTrue(b.contains("Device temp 0x1010/0x91: raw u16=2750 (0x0abe) -> 27.5 C"), b)
        assertTrue(b.contains("VTEMP 0x010F/0x86 type 0: raw u16=65526 s16=-10 (0xfff6)"), b)
        assertTrue(b.contains("FPC temp: not read") && b.contains("VTEMP K/N 0x1010/0x94 (3 x int32 / 10000): K=1.5 N=-2.0 third=0.01"), b)
        assertTrue(b.contains("no known degC / mV formula"), b)
        assertTrue(b.contains("at connect: 1") && b.contains("handshake step 7: 1"), "gain read-backs are listed with their source\n$b")
    }

    @Test fun gainReadBackAfterSetIsRecorded() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        d.setGain(GainMode.LOW); now += P.GAIN_QUIET_MS; d.readTelemetry()
        assertTrue(d.block().contains("verify after quiet window: 0"), d.block())
    }

    @Test fun rejectedTelemetryFieldIsMarkedUnreadable() = runBlocking {
        val fake = FakeThermalMaster(p3); fake.rejected += (P.CMD_REALTIME shl 8) or P.PARAM_REALTIME; val d = driver(fake); d.open()
        d.readTelemetry()
        assertTrue(d.block().contains("VTEMP 0x010F/0x86 type 0: (rejected / unreadable)"), d.block())
    }

    @Test fun infoLineSliceAndByteOrderAreDumped() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { counterBigEndian = true; countdown = { 200 }; sunProtect = true }; val d = driver(fake); d.open()
        assertTrue(d.block().contains("(no frame received yet)"))
        d.warmUp()
        val b = d.block()
        assertTrue(b.contains("Byte order: big-endian (validated by frame counter)"), b)
        assertTrue(b.contains("FFC countdown [byte 42] = c8"), "200 = 0xc8, a single byte\n$b")
        assertTrue(b.contains("Sun-protect flag [byte 82] = 01") && b.contains("Hardware sun-protect flag [byte 138] = 00"), b)
        assertTrue(b.contains("Frame counter [byte 128..129] = 00 "), b)
        assertTrue(b.contains("+000: ") && b.contains("+144: "), "hex dump covers the slice\n$b")
        assertTrue(b.contains("last decoded: counter="), b)
    }

    @Test fun unvalidatedInfoLineIsSaidSoInsteadOfGuessingAnOrder() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { frozenCounter = true }; val d = driver(fake); d.open(); d.warmUp()
        assertTrue(d.block().contains("Byte order: unvalidated"), d.block())
    }

    @Test fun nucCycleTraceHasPreShutterClosedAndReopenedTimings() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { countdown = { if (it < 10) 5 else if (it < 12) 1 else 0 } }; val d = driver(fake); d.open()
        fake.autoShutterCycle = false
        fake.shutterScript.addAll(listOf(0, 0, 0, 1))
        var guard = 0
        while (!d.block().contains("NUC cycles observed: 1") && guard++ < 60) d.step()
        repeat(20) { d.step() }
        val b = d.block()
        assertTrue(b.contains("NUC cycles observed: 1"), b)
        val line = b.lines().first { it.trim().startsWith("#1 started") }
        assertTrue(line.contains("camera countdown elapsed"), line)
        assertTrue(Regex("pre-shutter countdown at \\+[0-9.]+ s, \\d+ ms before the hold").containsMatchIn(line), line)
        assertTrue(Regex("shutter closed \\+\\d+ ms after start").containsMatchIn(line), line)
        assertTrue(Regex("shutter reopened \\+\\d+ ms after start").containsMatchIn(line), line)
        assertTrue(Regex("ended after \\d+ ms \\(shutter reported open").containsMatchIn(line) && line.contains("frames held"), line)
        assertTrue(b.contains("[NUC hold] raw=0 CLOSED") && b.contains("[NUC hold] raw=1 OPEN"), b)
    }

    @Test fun userCycleIsTracedWithoutAPreShutterCountdown() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        d.triggerShutter()
        repeat(20) { d.step() }
        val line = d.block().lines().first { it.trim().startsWith("#1 started") }
        assertTrue(line.contains("user requested shutter cycle") && line.contains("pre-shutter countdown not seen"), line)
    }

    @Test fun statusBusyRetriesAndErrorsAreListed() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        assertTrue(d.block().contains("(no busy retry or error status this session)"))
        fake.statusScript.addAll(listOf(1, 1, 1))
        d.setGain(GainMode.LOW); now += P.GAIN_QUIET_MS
        fake.rejected += (P.CMD_SHUTTER shl 8) or P.PARAM_SHUTTER
        d.triggerShutter()
        val b = d.block()
        assertTrue(b.contains("Busy retries: 3; busy time-outs: 0; unexpected status (not 1/2/3): 1"), b)
        assertTrue(b.contains("0x012f/0x41: done, 3 busy retries, final status byte 0x03"), b)
        assertTrue(b.contains("0x0136/0x43: error-status, 0 busy retries, final status byte 0x00"), b)
    }

    @Test fun exportingTheBlockSendsNoUsbCommand() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open(); d.warmUp()
        val before = fake.sentCommands.size; val statusBefore = fake.statusReads
        repeat(3) { d.diagnosticReport() }
        assertEquals(before, fake.sentCommands.size, "read-only: building the block never touches the camera")
        assertEquals(statusBefore, fake.statusReads)
    }

    @Test fun recordedHistoryStaysBounded() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        repeat(200) { d.readTelemetry() }
        val polls = d.diagnosticReport().count { it.startsWith("  +") && it.contains("[telemetry poll]") }
        assertEquals(com.openir.device.thermalmaster.ThermalMasterDiagnostics.MAX_SHUTTER_POLLS, polls)
    }

    @Test fun p1KeepsItsLegacyBehaviourAndContributesNoBlock() = runBlocking {
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake); d.open()
        assertTrue(d.diagnosticReport().isEmpty())
    }

    // ---------------------------------------------------------------- gain settle, reported gain, telemetry back-off, info-line temperatures

    private fun quietDriver(fake: FakeThermalMaster, sleeps: MutableList<Long> = mutableListOf()) = ThermalMasterP3Driver(fake, { now }, { sleeps += it })

    @Test fun afterAGainCommandNoControlTransferIsSentUntilTheQuietWindowEnds() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = quietDriver(fake); d.open(); assertNotNull(d.readTelemetry())
        val before = fake.sentCommands.size; val readBacks = fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size
        d.setGain(GainMode.LOW)
        assertEquals(before + 1, fake.sentCommands.size, "only the gain command itself, no immediate read-back")
        assertEquals(readBacks, fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size)
        assertEquals(GainMode.LOW, d.reportedGain, "the requested gain is reported at once")
        now += P.GAIN_QUIET_MS - 1
        val cached = d.readTelemetry()
        assertEquals(before + 1, fake.sentCommands.size, "telemetry polling is paused for the whole window")
        assertNotNull(cached, "the last telemetry is kept so the card does not blank out")
        assertTrue(d.block().contains("telemetry polling paused") && d.block().contains("control channel quiet for ${P.GAIN_QUIET_MS} ms"), d.block())
    }

    @Test fun theGainIsVerifiedOnceWhenTheQuietWindowHasEnded() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = quietDriver(fake); d.open()
        val readBacks = fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size
        d.setGain(GainMode.LOW)
        now += P.GAIN_QUIET_MS
        assertNotNull(d.readTelemetry()); assertNotNull(d.readTelemetry())
        assertEquals(readBacks + 1, fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size, "exactly one verification read, after the window")
        assertTrue(logs().any { it.contains("verified after the quiet window") })
        assertTrue(d.block().contains("verify after quiet window: 0"), d.block())
    }

    @Test fun aMismatchAfterTheQuietWindowMakesFramesFollowTheCamera() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { ignoreGainSet = true }; val d = quietDriver(fake); d.open(); d.warmUp()
        d.setGain(GainMode.LOW); now += P.GAIN_QUIET_MS
        d.readTelemetry()
        assertEquals(GainMode.HIGH, d.reportedGain)
        assertTrue(logs(LogLevel.WARN).any { it.contains("although LOW was requested") })
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain)
    }

    @Test fun shutterCommandsAndShutterPollsWaitOutTheQuietWindow() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = quietDriver(fake); d.open(); d.warmUp()
        d.setGain(GainMode.LOW)
        val polls = fake.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size
        d.triggerShutter()
        assertEquals(0, fake.shutterTriggers, "a manual shutter cannot be sent while the camera recalibrates")
        assertTrue(logs(LogLevel.WARN).any { it.contains("Shutter command ignored") })
        fake.injectPartialFrame()                                  // a partial frame starts a hold; its shutter polls are suppressed too
        repeat(8) { d.step() }
        assertEquals(polls, fake.commandsOf(P.CMD_FFC, P.PARAM_SHUTTER_STATE).size, "no shutter-state poll inside the window")
        repeat(30) { d.step() }
        assertEquals(NucPhase.IDLE, d.nucPhase, "the hold still ends, by the nominal fallback")
    }

    @Test fun aSecondGainCommandWaitsForTheFirstToSettle() = runBlocking {
        val fake = FakeThermalMaster(p3); val sleeps = mutableListOf<Long>(); val d = quietDriver(fake, sleeps); d.open(); sleeps.clear()
        d.setGain(GainMode.LOW)
        now += 1_000
        d.setGain(GainMode.HIGH)
        assertEquals(listOf(P.GAIN_QUIET_MS - 1_000), sleeps, "waits only for what is left of the window")
        assertEquals(2, fake.commandsOf(P.CMD_GAIN, P.PARAM_GAIN).size)
    }

    @Test fun cameraWithoutAQuietWindowStillReadsTheGainBackAtOnce() = runBlocking {
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake); d.open()
        val before = fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size
        d.setGain(GainMode.LOW)
        assertEquals(before + 1, fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size)
    }

    @Test fun aReadBackThatIsNotReadyDoesNotFailAGainChangeOnACameraWithoutAQuietWindow() = runBlocking {
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake); d.open()
        fake.rejected += (P.CMD_GAIN shl 8) or P.PARAM_READ; fake.rejectedStatus = 4
        d.setGain(GainMode.LOW)
        assertNotNull(d.frame())
        Unit
    }

    @Test fun reportedGainIsTheCamerasOwnAnswerAtConnect() = runBlocking {
        for (g in listOf(1 to GainMode.HIGH, 0 to GainMode.LOW)) {
            val fake = FakeThermalMaster(p3).apply { gain = g.first }; val d = driver(fake)
            assertNull(d.reportedGain, "unknown before the camera was asked"); d.open()
            assertEquals(g.second, d.reportedGain)
        }
    }

    @Test fun aTelemetryFieldTheCameraKeepsRefusingIsDroppedFromPolling() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driverWithDeviceTemp(fake); d.open()
        fake.rejected += (P.CMD_SYSTEM shl 8) or P.PARAM_DEVICE_TEMP; fake.rejectedStatus = 4
        repeat(P.TELEMETRY_MAX_FAILURES) { assertNotNull(d.readTelemetry()) }
        val sent = fake.commandsOf(P.CMD_SYSTEM, P.PARAM_DEVICE_TEMP).size
        repeat(3) { assertNotNull(d.readTelemetry()) }
        assertEquals(sent, fake.commandsOf(P.CMD_SYSTEM, P.PARAM_DEVICE_TEMP).size, "no more traffic for the refused field")
        assertEquals(1, logs(LogLevel.WARN).count { it.contains("no longer polled") })
        val b = d.block()
        assertTrue(b.contains("NOTE") && b.contains("device temperature (0x1010/0x91)") && b.contains("status 04"), b)
        assertTrue(b.contains("Device temp 0x1010/0x91: (rejected / unreadable)"), b)
        assertEquals(3100, assertNotNull(d.readTelemetry()).sensorTempRaw, "the other fields keep working")
    }

    @Test fun infoLineMaxAndMinTemperaturesAreDecodedForCrossChecking() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { infoLineExtra = mapOf(140 to 1, 141 to 0xad, 143 to 0x40, 145 to 0x60, 146 to 0x4d, 147 to 0x94, 149 to 1, 151 to 0x54, 152 to 0x49) }
        val d = driver(fake); d.open(); d.warmUp()
        val b = d.block()
        assertTrue(b.contains("Frame-info enable [byte 140] = 01"), b)
        assertTrue(b.contains("Max temp [bytes 141..146]: x=173 y=64 raw 19808 = 36.3") && b.contains("Min temp [bytes 147..152]: x=148 y=1 raw 18772 = 20.1"), b)
    }
}
