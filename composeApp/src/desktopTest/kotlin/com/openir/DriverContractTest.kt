package com.openir

import com.openir.device.CameraConnectionState
import com.openir.device.CameraDeviceProfile
import com.openir.device.CameraDriverRegistry
import com.openir.device.ConnectedCameraDetails
import com.openir.device.GainMode
import com.openir.device.ThermalCameraDriverFactory
import com.openir.device.UsbConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A simulated device for one profile: a [UsbConnection] that streams frames whose raw word at pixel i is [expectedRaw]`(i)`. */
class DeviceFixture(val connection: UsbConnection, val expectedRaw: (pixel: Int) -> Int)

/**
 * Every driver registered in [CameraDriverRegistry.Default] must have a fixture here (keyed by factory id), so the contract suite can
 * exercise it without hardware. A driver without a fixture fails [everyRegisteredDriverHasAFixture]: adding a camera means
 * adding its fixture next to its own driver tests, never editing another camera's.
 */
private val fixtures: Map<String, (CameraDeviceProfile) -> DeviceFixture> = mapOf(
    "thermalmaster" to { profile -> val fake = FakeThermalMaster(profile); DeviceFixture(fake, fake.expectedRaw) },
)

class DriverContractTest {
    private val registry = CameraDriverRegistry.Default
    private val all: List<Pair<ThermalCameraDriverFactory, CameraDeviceProfile>> = registry.factories.flatMap { f -> f.profiles.map { f to it } }

    @Test fun registryIsNotEmptyAndUnambiguous() {
        assertTrue(all.isNotEmpty())
        assertEquals(all.size, all.map { it.second.id }.toSet().size, "profile ids must be unique")
        assertEquals(all.size, all.map { it.second.vendorId to it.second.productId }.toSet().size, "VID:PID must map to exactly one profile")
        assertEquals(registry.factories.size, registry.factories.map { it.id }.toSet().size, "factory ids must be unique")
    }

    @Test fun everyRegisteredDriverHasAFixture() {
        for (f in registry.factories) assertNotNull(fixtures[f.id], "Driver '${f.id}' has no DeviceFixture in DriverContractTest: add one next to the driver's tests")
    }

    @Test fun profilesAreValid() = all.forEach { (_, p) ->
        assertTrue(p.id.isNotBlank() && p.displayName.isNotBlank() && p.manufacturer.isNotBlank() && p.driverName.isNotBlank() && p.protocolName.isNotBlank(), p.id)
        assertTrue(p.width > 0 && p.height > 0 && p.nativeFps in 1..120, "${p.id} geometry / fps")
        assertTrue(!p.isSimulated, "${p.id}: simulated profiles must not be registered for USB")
        assertTrue(p.gainModes.isNotEmpty() && p.gainModes.toSet().size == p.gainModes.size, "${p.id} gain modes")
        p.gainModes.forEach { g -> val r = p.rangeCelsius(g); assertTrue(r.start < r.endInclusive && r.start > -273.15, "${p.id} $g range") }
        assertEquals(p.capabilities.gainSwitching, p.gainModes.size > 1, "${p.id}: gainSwitching must match its gain modes")
        assertTrue(registry.profileFor(p.vendorId, p.productId) === p)
    }

    @Test fun detailsAreValidForEveryState() = all.forEach { (f, p) ->
        val driver = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
        for (state in CameraConnectionState.entries) {
            val d: ConnectedCameraDetails = driver.describe(state)
            assertEquals(p.displayName, d.modelName); assertEquals(p.manufacturer, d.manufacturer)
            assertEquals(p.vendorId, d.vendorId); assertEquals(p.productId, d.productId)
            assertEquals(p.width, d.width); assertEquals(p.height, d.height); assertEquals(p.nativeFps, d.nativeFps)
            assertEquals(p.capabilities, d.capabilities); assertEquals(state, d.connectionState)
            assertEquals(p.gainModes, d.gainRanges.map { it.first })
            assertTrue(d.driverName.isNotBlank() && d.protocolName.isNotBlank())
            assertTrue(d.extras.all { (k, v) -> k.isNotBlank() && v.isNotBlank() })
        }
    }

    @Test fun eachPlugInGetsAFreshDriverInstance() = all.forEach { (f, p) ->
        val a = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
        val b = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
        assertNotEquals(a, b); assertTrue(a.profile === p && b.profile === p)
    }

    @Test fun lifecycleAndFrameOutputAreClean() = runBlocking {
        for ((f, p) in all) {
            val fx = fixtures.getValue(f.id)(p)
            val driver = registry.createDriver(p, fx.connection)
            driver.open()
            // Only exercise commands the camera declares; unsupported ones must never be needed.
            if (driver.capabilities.gainSwitching) p.gainModes.forEach { driver.setGain(it) }
            if (driver.capabilities.manualShutter) driver.triggerShutter()
            var frame = driver.readFrame(); var tries = 0
            // A driver may drop partial / resync frames (and hold the picture during a shutter cycle), but must deliver soon. Reads are
            // paced at the camera's frame period, as on real hardware, because a hardware-driven hold follows real time.
            while (frame == null && tries++ < 40) { delay(p.frameIntervalMs); frame = driver.readFrame() }
            val fr = assertNotNull(frame, "${p.id}: no frame after 40 paced reads")
            assertTrue(fr.profile === p, "${p.id}: frame must carry its own profile")
            assertEquals(p.width * p.height, fr.raw.size, "${p.id}: raw matrix must be exactly width*height")
            for (i in fr.raw.indices) assertEquals(fx.expectedRaw(i), fr.raw[i], "${p.id}: raw word $i (unpacking / endianness)")
            val lo = p.gainModes.minOf { p.rangeCelsius(it).start }; val hi = p.gainModes.maxOf { p.rangeCelsius(it).endInclusive }
            assertEquals(fr.raw.size, fr.celsius.size)
            assertTrue(fr.celsius.all { it.isFinite() && it in lo.toFloat()..hi.toFloat() }, "${p.id}: celsius must be finite and inside the declared range")
            val second = driver.readFrame() ?: driver.readFrame()
            if (second != null) assertEquals(fr.serial + 1, second.serial, "${p.id}: frame serials are consecutive (no dropped / duplicated frames)")
            driver.close(); driver.close()  // closing twice must be harmless
        }
    }

    @Test fun telemetryCapabilityIsHonestForEveryDriver() = runBlocking {
        for ((f, p) in all) {
            val driver = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
            driver.open()
            val t = driver.readTelemetry()
            if (driver.capabilities.telemetry) {
                assertNotNull(t, "${p.id} declares telemetry but returned none"); assertTrue(!t.isEmpty && t.rows().all { (k, v) -> k.isNotBlank() && v.isNotBlank() }, "${p.id} telemetry rows")
            } else assertEquals(null, t, "${p.id} does not declare telemetry, so it must not report any")
            driver.close()
        }
    }

    @Test fun hardwareNucStateCapabilityIsHonestForEveryDriver() = runBlocking {
        for ((f, p) in all) {
            val driver = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
            driver.open()
            val frames = (1..20).mapNotNull { driver.readFrame() }
            assertTrue(frames.isNotEmpty(), "${p.id}: frames")
            if (driver.capabilities.hardwareNucState) {
                assertTrue(frames.any { it.hardware != null }, "${p.id} declares hardware NUC state but frames never carry it")
                assertEquals(com.openir.device.NucPhase.IDLE, driver.nucPhase, "${p.id}: idle when no cycle is scheduled")
            } else {
                assertTrue(frames.all { it.hardware == null }, "${p.id} does not declare hardware NUC state"); assertEquals(com.openir.device.NucPhase.IDLE, driver.nucPhase)
            }
            driver.close()
        }
    }

    @Test fun identityDetailsAreCleanAfterOpen() = runBlocking {
        for ((f, p) in all) {
            val driver = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
            driver.open()
            val d = driver.describe(CameraConnectionState.STREAMING)
            assertTrue(d.extras.all { (k, v) -> k.isNotBlank() && v.isNotBlank() && !k.contains("Model register") }, "${p.id} extras")
            assertTrue(d.firmwareVersion?.isNotBlank() ?: true && d.serialNumber?.isNotBlank() ?: true)
            driver.close()
        }
    }

    @Test fun hardwareDiagnosticBlockIsOptInForEveryDriver() = runBlocking {
        for ((f, p) in all) {
            val driver = registry.createDriver(p, fixtures.getValue(f.id)(p).connection)
            driver.open()
            val lines = driver.diagnosticReport()
            if (p.capabilities.telemetry || p.capabilities.hardwareNucState) {
                assertTrue(lines.firstOrNull()?.startsWith("[") == true && lines.first().endsWith("]"), "${p.id}: a heading line comes first")
                assertTrue(lines.none { it.contains("\u0000") }, "${p.id}: plain text only")
            } else assertTrue(lines.isEmpty(), "${p.id} declares no telemetry / hardware NUC state, so it adds nothing to the Debug Logs export")
            driver.close()
        }
    }
}
