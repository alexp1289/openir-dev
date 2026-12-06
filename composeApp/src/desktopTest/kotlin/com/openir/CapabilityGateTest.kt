package com.openir

import com.openir.device.CameraCapabilities
import com.openir.device.CameraDeviceProfile
import com.openir.device.CameraDriverRegistry
import com.openir.device.CameraManager
import com.openir.device.CameraStatus
import com.openir.device.GainMode
import com.openir.device.ThermalCameraDriver
import com.openir.device.ThermalCameraDriverFactory
import com.openir.device.ThermalFrame
import com.openir.device.UsbConnection
import com.openir.device.UsbDeviceDescriptor
import com.openir.device.UsbTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Proves the manager never sends a command the active camera does not declare, whatever the UI asks for. */
class CapabilityGateTest {
    private class Counts { val gain = AtomicInteger(); val shutter = AtomicInteger(); val hwEmissivity = AtomicInteger(); val hwOffset = AtomicInteger(); val telemetry = AtomicInteger() }

    private fun profile(id: String, pid: Int, caps: CameraCapabilities) = CameraDeviceProfile(
        id = id, displayName = id, manufacturer = "Test", driverName = "Test driver", protocolName = "Test",
        vendorId = 0x7777, productId = pid, width = 32, height = 24, nativeFps = 25,
        gainModes = if (caps.gainSwitching) listOf(GainMode.HIGH, GainMode.LOW) else listOf(GainMode.HIGH),
        capabilities = caps, isSimulated = false, autoNucIntervalSeconds = null,
        highGainRange = 0.0..100.0, lowGainRange = 0.0..200.0, factoryRawToCelsius = { r, _ -> r / 10.0 },
    )

    private fun run(caps: CameraCapabilities, body: suspend (CameraManager, Counts) -> Unit) = runBlocking {
        val counts = Counts()
        val p = profile("t", 1, caps)
        val factory = object : ThermalCameraDriverFactory {
            override val id = "test"; override val profiles = listOf(p)
            override fun create(connection: UsbConnection, profile: CameraDeviceProfile) = object : ThermalCameraDriver {
                override val profile = profile
                override suspend fun open() {}
                override suspend fun readFrame(): ThermalFrame? { delay(20); return ThermalFrame(profile, GainMode.HIGH, IntArray(32 * 24), 0) }
                override suspend fun setGain(gain: GainMode) { counts.gain.incrementAndGet() }
                override suspend fun triggerShutter() { counts.shutter.incrementAndGet() }
                override suspend fun setHardwareEmissivity(emissivity: Double) { counts.hwEmissivity.incrementAndGet() }
                override suspend fun setHardwareOffset(offsetC: Double) { counts.hwOffset.incrementAndGet() }
                override suspend fun readTelemetry(): com.openir.device.CameraTelemetry? { counts.telemetry.incrementAndGet(); return com.openir.device.CameraTelemetry(deviceTempC = 31.5) }
                override fun close() {}
            }
        }
        val usb = object : UsbTransport {
            override fun listDevices() = listOf(UsbDeviceDescriptor(0x7777, 1, "fake", null))
            override suspend fun open(device: UsbDeviceDescriptor): UsbConnection = object : UsbConnection {
                override fun claimInterface(number: Int) = true
                override fun setAlternateSetting(number: Int, alternate: Int) = true
                override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = 0
                override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = 0
                override fun clearHalt(endpoint: Int) {}
                override fun close() {}
            }
        }
        val manager = CameraManager(usb, CameraDriverRegistry(listOf(factory)))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            manager.start(scope)
            withTimeout(10_000) { while (manager.status.value !is CameraStatus.Live) delay(20) }
            body(manager, counts)
        } finally { scope.cancel() }
    }

    @Test fun incapableCameraReceivesNoOptionalCommands() = run(CameraCapabilities.Minimal) { m, c ->
        m.setGain(GainMode.LOW); m.triggerShutter()
        assertEquals(false, m.setHardwareEmissivity(0.8)); assertEquals(false, m.setHardwareOffset(1.0))
        assertEquals(0, c.gain.get() + c.shutter.get() + c.hwEmissivity.get() + c.hwOffset.get())
    }

    @Test fun capableCameraReceivesExactlyTheDeclaredCommands() = run(CameraCapabilities(manualShutter = true, gainSwitching = true, hardwareEmissivity = true)) { m, c ->
        val initialGain = c.gain.get()                      // the stored gain is applied once at connect
        m.setGain(GainMode.LOW); m.triggerShutter()
        assertTrue(m.setHardwareEmissivity(0.8)); assertEquals(false, m.setHardwareOffset(1.0))
        assertEquals(initialGain + 1, c.gain.get()); assertEquals(1, c.shutter.get())
        assertEquals(1, c.hwEmissivity.get()); assertEquals(0, c.hwOffset.get())
    }

    @Test fun telemetryIsNeverPolledForACameraThatDoesNotDeclareIt() = run(CameraCapabilities.Minimal) { m, c ->
        delay(com.openir.device.TELEMETRY_POLL_MS + 700)
        assertEquals(0, c.telemetry.get()); assertEquals(null, m.telemetry.value)
    }

    @Test fun telemetryIsPolledAndPublishedWhenDeclared() = run(CameraCapabilities(manualShutter = false, gainSwitching = false, telemetry = true)) { m, c ->
        withTimeout(8_000) { while (m.telemetry.value == null) delay(50) }
        assertTrue(c.telemetry.get() >= 1); assertEquals(31.5, m.telemetry.value?.deviceTempC)
    }
}
