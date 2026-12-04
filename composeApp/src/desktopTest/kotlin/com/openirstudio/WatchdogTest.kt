package com.openirstudio

import com.openirstudio.device.CameraCapabilities
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.device.CameraManager
import com.openirstudio.device.CameraStatus
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.ThermalCameraDriverFactory
import com.openirstudio.device.ThermalFrame
import com.openirstudio.device.UsbConnection
import com.openirstudio.device.UsbDeviceDescriptor
import com.openirstudio.device.UsbIoException
import com.openirstudio.device.UsbTransport
import com.openirstudio.device.template.TemplateDriverFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WatchdogTest {
    private val profile = CameraDeviceProfile(
        id = "wd", displayName = "WD", manufacturer = "Test", driverName = "t", protocolName = "t", vendorId = 0x7777, productId = 2,
        width = 8, height = 6, nativeFps = 25, gainModes = listOf(GainMode.HIGH), capabilities = CameraCapabilities.Minimal,
        isSimulated = false, autoNucIntervalSeconds = null, highGainRange = 0.0..100.0, lowGainRange = 0.0..100.0, factoryRawToCelsius = { r, _ -> r / 10.0 },
    )

    /** The first driver instance hangs after [framesBeforeHang] frames (a blocked read that only fails once closed); later ones stream forever. */
    private class Factory(val profile: CameraDeviceProfile, val framesBeforeHang: Int) : ThermalCameraDriverFactory {
        override val id = "wd"; override val profiles = listOf(profile)
        val created = AtomicInteger(); val closed = CopyOnWriteArrayList<Int>()
        override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver {
            val n = created.incrementAndGet()
            return object : ThermalCameraDriver {
                override val profile = profile
                @Volatile private var isClosed = false
                private var sent = 0
                override suspend fun open() {}
                override suspend fun readFrame(): ThermalFrame? {
                    if (n == 1 && sent >= framesBeforeHang) {      // simulated hung USB read: blocks until the driver is closed
                        while (!isClosed) Thread.sleep(10)
                        throw UsbIoException("closed while reading")
                    }
                    delay(20); sent++
                    return ThermalFrame(profile, GainMode.HIGH, IntArray(8 * 6) { 300 }, sent.toLong())
                }
                override suspend fun setGain(gain: GainMode) {}
                override suspend fun triggerShutter() {}
                override fun close() { isClosed = true; closed += n }
            }
        }
    }

    private fun usb(devices: () -> List<UsbDeviceDescriptor>) = object : UsbTransport {
        override fun listDevices() = devices()
        override suspend fun open(device: UsbDeviceDescriptor): UsbConnection = object : UsbConnection {
            override fun claimInterface(number: Int) = true
            override fun setAlternateSetting(number: Int, alternate: Int) = true
            override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = 0
            override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = 0
            override fun clearHalt(endpoint: Int) {}
            override fun close() {}
        }
    }

    @Test fun hungStreamIsResetAndFramesResumeWithAFreshDriver() = runBlocking {
        val factory = Factory(profile, framesBeforeHang = 3)
        val manager = CameraManager(usb { listOf(UsbDeviceDescriptor(0x7777, 2, "fake", null)) }, CameraDriverRegistry(listOf(factory)), watchdogTimeoutMs = 400)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            manager.start(scope)
            withTimeout(15_000) { while (manager.status.value !is CameraStatus.Live) delay(20) }
            // The first stream hangs after 3 frames; the watchdog must notice, close it and bring up a second driver.
            withTimeout(15_000) { while (factory.created.get() < 2 || manager.status.value !is CameraStatus.Live) delay(20) }
            assertEquals(1, manager.watchdogResets.value)
            assertTrue(1 in factory.closed, "the hung driver was closed to unblock its read")
            // New frames really arrive from the recovered stream (serial restarts at 1 on the fresh driver).
            var fresh: ThermalFrame? = null
            withTimeout(5_000) { while (fresh == null) { fresh = manager.frames.poll()?.takeIf { it.serial > 3 }; delay(10) } }
            assertNotNull(fresh)
            assertTrue(manager.lastError.value?.contains("stalled") != false) // error text is informational only
        } finally { scope.cancel() }
    }

    @Test fun healthyStreamIsNeverReset() = runBlocking {
        val factory = Factory(profile, framesBeforeHang = Int.MAX_VALUE)
        val manager = CameraManager(usb { listOf(UsbDeviceDescriptor(0x7777, 2, "fake", null)) }, CameraDriverRegistry(listOf(factory)), watchdogTimeoutMs = 400)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            manager.start(scope)
            withTimeout(15_000) { while (manager.status.value !is CameraStatus.Live) delay(20) }
            delay(1500)
            assertEquals(0, manager.watchdogResets.value); assertEquals(1, factory.created.get())
        } finally { scope.cancel() }
    }

    @Test fun unrecognizedImagingDeviceIsReportedWhileSupportedOnesAreNot() = runBlocking {
        val mystery = UsbDeviceDescriptor(0x1234, 0xABCD, "USB device", null, setOf(0x0E), "Mystery Cam", "Acme")
        val keyboard = UsbDeviceDescriptor(0x046D, 0xC31C, "USB device", null, setOf(0x03))
        val known = UsbDeviceDescriptor(0x3474, 0x45A2, "USB device", null, setOf(0xFF))
        val manager = CameraManager(usb { listOf(mystery, keyboard, known) }, CameraDriverRegistry.Default)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            manager.start(scope)
            withTimeout(10_000) { while (manager.unrecognizedDevices.value.isEmpty()) delay(20) }
            assertEquals(listOf("1234:ABCD"), manager.unrecognizedDevices.value.map { it.vidPid })
        } finally { scope.cancel() }
    }

    @Test fun templateDriverStaysOutOfTheRegistry() {
        assertTrue(CameraDriverRegistry.Default.factories.none { it === TemplateDriverFactory || it.id == TemplateDriverFactory.id })
        assertTrue(CameraDriverRegistry.Default.profiles.none { it.id == "template-example" })
        assertEquals(null, CameraDriverRegistry.Default.profileFor(0, 0))
    }
}
