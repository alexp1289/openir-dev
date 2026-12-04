package com.openirstudio

import com.openirstudio.device.CameraConnectionState
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.device.ConnectedCameraDetails
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalCameraDriverFactory
import com.openirstudio.device.UsbConnection
import com.openirstudio.device.thermalmaster.ThermalMasterProtocol as P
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
    "thermalmaster" to { profile ->
        val w = profile.width; val h = profile.height
        val total = P.frameBytes(w, h) + 2 * P.MARKER_SIZE
        val base = P.MARKER_SIZE + 2 * P.thermalWordOffset(w, h)
        val expected = { i: Int -> 300 * 64 + (i % 97) }            // 26.85 deg C plus a small per-pixel pattern
        var serial = 0
        val queue = ArrayDeque<ByteArray>()
        fun nextFrame() {
            val b = ByteArray(total)
            for (m in listOf(0, total - P.MARKER_SIZE)) { b[m + 1] = P.SYNC_START_EVEN.toByte(); for (k in 0..3) b[m + P.CNT1_OFFSET + k] = (serial shr (8 * k)).toByte() }
            for (i in 0 until w * h) { val v = expected(i); b[base + 2 * i] = v.toByte(); b[base + 2 * i + 1] = (v shr 8).toByte() }
            serial++
            var pos = 0
            while (pos < total - P.MARKER_SIZE) { val n = minOf(P.BULK_CHUNK, total - P.MARKER_SIZE - pos); queue.add(b.copyOfRange(pos, pos + n)); pos += n }
            queue.add(b.copyOfRange(total - P.MARKER_SIZE, total))
        }
        DeviceFixture(object : UsbConnection {
            override fun claimInterface(number: Int) = true
            override fun setAlternateSetting(number: Int, alternate: Int) = true
            override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = maxOf(length, 0)
            override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int {
                if (queue.isEmpty()) nextFrame()
                val c = queue.removeFirst(); c.copyInto(buffer); return c.size
            }
            override fun clearHalt(endpoint: Int) {}
            override fun close() {}
        }, expected)
    },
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
            while (frame == null && tries++ < 10) frame = driver.readFrame() // a driver may drop partial / resync frames, but must deliver soon
            val fr = assertNotNull(frame, "${p.id}: no frame after 10 reads")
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
}
