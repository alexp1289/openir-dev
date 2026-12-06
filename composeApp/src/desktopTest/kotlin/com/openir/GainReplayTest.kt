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
import com.openir.device.UsbIoException
import com.openir.device.UsbTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A camera that resets its USB bus when the gain changes (the P3 does) must never be sent into a loop: the stored gain is not
 * re-sent when the camera already runs it, nor after a session that a gain command had just ended.
 */
class GainReplayTest {
    private val caps = CameraCapabilities(manualShutter = false, gainSwitching = true)
    private val profile = CameraDeviceProfile(
        id = "gr", displayName = "GR", manufacturer = "Test", driverName = "t", protocolName = "t", vendorId = 0x7779, productId = 4,
        width = 8, height = 6, nativeFps = 25, gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = caps,
        isSimulated = false, autoNucIntervalSeconds = null, highGainRange = 0.0..100.0, lowGainRange = 0.0..100.0, factoryRawToCelsius = { r, _ -> r / 10.0 },
    )

    private class Harness(val profile: CameraDeviceProfile, val bootGain: GainMode, val resetsOnGainChange: Boolean) {
        val setGainCalls = AtomicInteger(); val sessions = AtomicInteger(); val adopted = CopyOnWriteArrayList<GainMode>()
        val factory = object : ThermalCameraDriverFactory {
            override val id = "gr"; override val profiles = listOf(profile)
            override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver {
                sessions.incrementAndGet()
                return object : ThermalCameraDriver {
                    override val profile = profile
                    @Volatile private var gainChanged = false
                    override val reportedGain: GainMode = bootGain          // a camera that boots into [bootGain] and reports it
                    override suspend fun open() {}
                    override suspend fun readFrame(): ThermalFrame? {
                        delay(20)
                        if (gainChanged && resetsOnGainChange) throw UsbIoException("device detached")
                        return ThermalFrame(profile, bootGain, IntArray(8 * 6) { 300 }, 1)
                    }
                    override suspend fun setGain(gain: GainMode) { setGainCalls.incrementAndGet(); gainChanged = true }
                    override suspend fun triggerShutter() {}
                    override fun close() {}
                }
            }
        }
    }

    private fun run(h: Harness, storedGain: GainMode, body: suspend (CameraManager) -> Unit) = runBlocking {
        val usb = object : UsbTransport {
            override fun listDevices() = listOf(UsbDeviceDescriptor(0x7779, 4, "fake", null))
            override suspend fun open(device: UsbDeviceDescriptor): UsbConnection = object : UsbConnection {
                override fun claimInterface(number: Int) = true
                override fun setAlternateSetting(number: Int, alternate: Int) = true
                override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = 0
                override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = 0
                override fun clearHalt(endpoint: Int) {}
                override fun close() {}
            }
        }
        val m = CameraManager(usb, CameraDriverRegistry(listOf(h.factory)))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            m.setGain(storedGain) // stored while no camera is attached, like the persisted setting at launch
            scope.launch { m.gainAdopted.collect { h.adopted += it } }
            m.start(scope)
            body(m)
        } finally { scope.cancel() }
    }

    @Test fun aCameraAlreadyInTheStoredGainIsNotSentTheCommandAgain() {
        val h = Harness(profile, bootGain = GainMode.LOW, resetsOnGainChange = true)
        run(h, GainMode.LOW) { m ->
            withTimeout(10_000) { while (m.status.value !is CameraStatus.Live) delay(20) }
            delay(400)
            assertEquals(0, h.setGainCalls.get(), "no command, so nothing can reset the bus")
            assertEquals(1, h.sessions.get())
        }
    }

    @Test fun aSessionLostRightAfterAGainCommandDoesNotReplayItOnReconnect() {
        val h = Harness(profile, bootGain = GainMode.HIGH, resetsOnGainChange = true)
        run(h, GainMode.LOW) { m ->
            withTimeout(20_000) { while (h.sessions.get() < 2 || m.status.value !is CameraStatus.Live) delay(20) }
            delay(1_000)
            assertEquals(1, h.setGainCalls.get(), "sent once, then the re-attached camera is left in the gain it booted into")
            assertEquals(listOf(GainMode.HIGH), h.adopted.toList(), "the UI is told the camera really runs High Gain")
            assertTrue(h.sessions.get() <= 3, "no reconnect loop: ${h.sessions.get()} sessions")
        }
    }

    @Test fun aCameraThatDoesNotResetKeepsNormalGainHandling() {
        val h = Harness(profile, bootGain = GainMode.HIGH, resetsOnGainChange = false)
        run(h, GainMode.LOW) { m ->
            withTimeout(10_000) { while (m.status.value !is CameraStatus.Live) delay(20) }
            delay(400)
            assertEquals(1, h.setGainCalls.get(), "the stored gain is applied once at connect")
            assertEquals(1, h.sessions.get())
            assertTrue(h.adopted.isEmpty())
        }
    }
}
