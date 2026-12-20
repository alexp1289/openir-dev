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
import com.openir.device.UsbHotplug
import com.openir.device.UsbIoException
import com.openir.device.UsbTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertTrue

class HotplugTest {
    private val profile = CameraDeviceProfile(
        id = "hp", displayName = "HP", manufacturer = "Test", driverName = "t", protocolName = "t", vendorId = 0x7778, productId = 3,
        width = 8, height = 6, nativeFps = 25, gainModes = listOf(GainMode.HIGH), capabilities = CameraCapabilities.Minimal,
        isSimulated = false, autoNucIntervalSeconds = null, highGainRange = 0.0..100.0, lowGainRange = 0.0..100.0, factoryRawToCelsius = { r, _ -> r / 10.0 },
    )
    private val device = UsbDeviceDescriptor(0x7778, 3, "fake", null)

    /** Reads block (like a real bulk transfer) until the driver is closed, then fail: only a detach can end the stream quickly. */
    private class Factory(val profile: CameraDeviceProfile) : ThermalCameraDriverFactory {
        override val id = "hp"; override val profiles = listOf(profile)
        val closed = CopyOnWriteArrayList<Int>(); var created = 0
        override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver {
            val n = ++created
            return object : ThermalCameraDriver {
                override val profile = profile
                @Volatile private var isClosed = false
                private var sent = 0
                override suspend fun open() {}
                override suspend fun readFrame(): ThermalFrame? {
                    if (sent >= 2) { while (!isClosed) Thread.sleep(5); throw UsbIoException("device detached") }
                    delay(10); sent++
                    return ThermalFrame(profile, GainMode.HIGH, IntArray(8 * 6) { 300 }, sent.toLong())
                }
                override suspend fun setGain(gain: GainMode) {}
                override suspend fun triggerShutter() {}
                override fun close() { isClosed = true; closed += n }
            }
        }
    }

    private class Usb(val present: AtomicBoolean, val device: UsbDeviceDescriptor) : UsbTransport {
        val events = MutableSharedFlow<UsbHotplug>(extraBufferCapacity = 8)
        override val hotplug: Flow<UsbHotplug> = events
        override fun listDevices() = if (present.get()) listOf(device) else emptyList()
        override suspend fun open(device: UsbDeviceDescriptor): UsbConnection = object : UsbConnection {
            override fun claimInterface(number: Int) = true
            override fun setAlternateSetting(number: Int, alternate: Int) = true
            override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = 0
            override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = 0
            override fun clearHalt(endpoint: Int) {}
            override fun close() {}
        }
    }

    @Test fun detachFallsBackToDemoQuicklyAndReattachResumesLive() = runBlocking {
        val factory = Factory(profile)
        val present = AtomicBoolean(true)
        val usb = Usb(present, device)
        // Long watchdog: only the hot-plug path (not the 3 s watchdog or the 2 s scan) can explain a fast transition.
        val manager = CameraManager(usb, CameraDriverRegistry(listOf(factory)), watchdogTimeoutMs = 60_000)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            manager.start(scope)
            withTimeout(10_000) { while (manager.status.value !is CameraStatus.Live) delay(10) }
            // Unplug.
            present.set(false); usb.events.emit(UsbHotplug(false, 0x7778, 3))
            // The watchdog is 60 s and the fake read only ends when the driver is closed, so only the hot-plug close can end the stream:
            // any budget far below 60 s proves the fast path (20 s still does). Teardown + the supervisor's 500 ms settle + log file writes need headroom on loaded CI runners.
            withTimeout(20_000) { while (manager.status.value !is CameraStatus.Demo) delay(10) }
            assertTrue(1 in factory.closed, "the live driver was closed (transfers torn down)")
            assertTrue(!manager.cameraPresent.value)
            // Replug while the app is open: re-enumerates and streams again with a fresh driver, no restart.
            present.set(true); usb.events.emit(UsbHotplug(true, 0x7778, 3))
            withTimeout(10_000) { while (manager.status.value !is CameraStatus.Live || factory.created < 2) delay(10) }
            assertTrue(manager.cameraPresent.value)
        } finally { scope.cancel() }
    }
}
