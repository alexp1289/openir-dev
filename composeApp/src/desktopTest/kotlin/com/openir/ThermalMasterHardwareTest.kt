package com.openir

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
    private suspend fun ThermalMasterP3Driver.step(): ThermalFrame? { val f = readFrame(); now += 40; return f }
    private suspend fun ThermalMasterP3Driver.stepUntilFrame(max: Int = 12): ThermalFrame { repeat(max) { step()?.let { return it } }; error("no frame in $max reads") }
    private suspend fun ThermalMasterP3Driver.warmUp(n: Int = 8) { repeat(n) { step() } }
    private fun logs(level: LogLevel? = null) = OpenIrLogger.snapshot().filter { level == null || it.level == level }.map { it.message }

    // ---------------------------------------------------------------- identity

    @Test fun identityRegistersAreSurfacedInDetails() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val det = d.describe(CameraConnectionState.STREAMING)
        assertEquals("00.00.02.21", det.firmwareVersion)
        assertEquals("P3SN0012345", det.serialNumber)
        val extras = det.extras.toMap()
        assertEquals("AC020-CHIP-0042", extras["Chip ID"]); assertEquals("Nov 03 2025", extras["Firmware compile date"])
        assertEquals("TM-P3-PN100", extras["Part number"]); assertEquals("SENSOR-9A", extras["Sensor ID"])
        assertFalse(extras.keys.any { it.contains("register", ignoreCase = true) }, "register 1/2 are labelled by what they are, not 'Model register'")
    }

    @Test fun identityRegisterRequestsUseTheDocumentedLengths() = runBlocking {
        val fake = FakeThermalMaster(p3); driver(fake).open()
        val reads = fake.commandsOf(P.CMD_READ_REGISTER, P.PARAM_READ).associate { (it[4].toInt() and 0xFF) to (it[12].toInt() and 0xFF) }
        assertEquals(30, reads[1]); assertEquals(12, reads[2])
        for (reg in 6..9) assertEquals(64, reads[reg], "register $reg")
    }

    @Test fun nonTextIdentityRegistersLeaveFieldsUnknownInsteadOfShowingNoise() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { registers[6] = "\u0001\u0002"; registers.remove(8) }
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
        assertTrue(fake.statusReads >= 4 + 2, "3 busy polls + done for the set, then the read-back's own status polls")
        assertEquals(0, fake.gain)
    }

    @Test fun rejectedCommandIsLoggedAsErrorAndFailsTheCall() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        fake.rejected += (P.CMD_GAIN shl 8) or P.PARAM_GAIN
        assertFailsWith<UsbIoException> { d.setGain(GainMode.LOW) }
        assertTrue(logs(LogLevel.ERROR).any { it.contains("rejected") && it.contains("0x012f") }, "status 2 / 3 is logged through OpenIrLogger")
    }

    @Test fun statusAbove1IsAnErrorForBothErrorCodes() = runBlocking {
        for (code in listOf(2, 3)) {
            OpenIrLogger.resetForTest()
            val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
            fake.statusScript.addFirst(code)
            assertFailsWith<UsbIoException> { d.triggerShutter() }
            assertTrue(logs(LogLevel.ERROR).any { it.contains("status $code") }, "status $code")
        }
    }

    @Test fun cameraStuckBusyTimesOutAndWarns() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        repeat(P.STATUS_MAX_BUSY_POLLS + 5) { fake.statusScript.add(1) }
        assertFailsWith<UsbIoException> { d.triggerShutter() }
        assertTrue(logs(LogLevel.WARN).any { it.contains("still busy") })
    }

    @Test fun p1KeepsTheLegacyStatusBehaviour() = runBlocking {
        assertFalse(ThermalMasterP1.profile.capabilities.telemetry); assertFalse(ThermalMasterP1.profile.capabilities.hardwareNucState)
        val fake = FakeThermalMaster(ThermalMasterP1.profile); val d = ThermalMasterP1Driver(fake)
        fake.statusScript.addFirst(2)                  // would be an error for the P3, but the P1 never interpreted it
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

    @Test fun setGainIsVerifiedByReadBack() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val readsBefore = fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size
        d.setGain(GainMode.LOW)
        assertEquals(readsBefore + 1, fake.commandsOf(P.CMD_GAIN, P.PARAM_READ).size, "one read-back after the set")
        assertEquals(GainMode.LOW, d.stepUntilFrame().gain)
        d.setGain(GainMode.HIGH)
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain)
    }

    @Test fun gainMismatchKeepsTheCamerasTruthAndWarns() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { ignoreGainSet = true }; val d = driver(fake); d.open()
        d.setGain(GainMode.LOW)
        assertEquals(2, fake.commandsOf(P.CMD_GAIN, P.PARAM_GAIN).size, "one retry")
        assertEquals(GainMode.HIGH, d.stepUntilFrame().gain, "frames carry the gain the camera really uses")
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
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val t = assertNotNull(d.readTelemetry())
        assertEquals(27.5, assertNotNull(t.deviceTempC), 1e-9)
        assertEquals(3100, t.sensorTempRaw); assertEquals(4100, t.fpcTempRaw); assertEquals(ShutterState.OPEN, t.shutter)
        assertEquals(listOf("Device temperature", "Sensor VTEMP (raw counts)", "FPC temperature (raw counts)", "Shutter"), t.rows().map { it.first })
        assertEquals("27.5 °C", t.rows().first().second)
    }

    @Test fun deviceTemperatureInKelvinHundredthsIsConverted() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { deviceTempRaw = 29915 }; val d = driver(fake); d.open()
        assertEquals(26.0, assertNotNull(d.readTelemetry()?.deviceTempC), 1e-6)
    }

    @Test fun rejectedTelemetryFieldIsOmittedNotFaked() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        fake.rejected += (P.CMD_REALTIME shl 8) or P.PARAM_REALTIME
        val t = assertNotNull(d.readTelemetry())
        assertNull(t.sensorTempRaw); assertNull(t.fpcTempRaw); assertNotNull(t.deviceTempC)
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

    @Test fun infoLineIsOnlyTrustedAfterTheCounterValidatesIt() = runBlocking {
        val fake = FakeThermalMaster(p3); val d = driver(fake); d.open()
        val results = (1..10).map { d.step() }.filterNotNull()
        assertNull(results.first().hardware, "no status on the first frame: nothing validated yet")
        val validated = results.mapNotNull { it.hardware }
        assertTrue(validated.isNotEmpty(), "validated after a few consecutive counter steps")
        assertEquals(validated.map { it.frameCounter!! }.sorted(), validated.map { it.frameCounter!! }, "counter rises with every frame")
    }

    @Test fun bigEndianInfoLineIsDetected() = runBlocking {
        val fake = FakeThermalMaster(p3).apply { counterBigEndian = true; countdown = { 300 } }; val d = driver(fake); d.open()
        d.warmUp()
        val hw = assertNotNull(d.stepUntilFrame().hardware)
        assertEquals(300, hw.ffcCountdown); assertTrue(hw.frameCounter!! > 0)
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
}
