package com.openirstudio

import com.openirstudio.device.CameraCapabilities
import com.openirstudio.device.CameraConnectionState
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.device.ConnectedCameraDetails
import com.openirstudio.device.DemoProfile
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.ThermalCameraDriverFactory
import com.openirstudio.device.ThermalFrame
import com.openirstudio.device.thermalmaster.ThermalMasterDriverFactory
import com.openirstudio.device.thermalmaster.p1.ThermalMasterP1
import com.openirstudio.device.thermalmaster.p3.ThermalMasterP3
import com.openirstudio.device.UsbConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A made-up 640x512 camera: proves a new driver plugs in through the registry alone. */
private object FakeFactory : ThermalCameraDriverFactory {
    val Hires = CameraDeviceProfile(
        id = "fake-640", displayName = "Fake 640", manufacturer = "Acme", driverName = "Fake driver", protocolName = "Fake",
        vendorId = 0x1234, productId = 0x0001, width = 640, height = 512, nativeFps = 30,
        gainModes = listOf(GainMode.HIGH), capabilities = CameraCapabilities.Minimal, isSimulated = false, autoNucIntervalSeconds = null,
        highGainRange = -40.0..550.0, lowGainRange = -40.0..550.0, factoryRawToCelsius = { raw, _ -> raw / 100.0 - 100.0 },
    )
    override val id = "fake"
    override val profiles = listOf(Hires)
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver = object : ThermalCameraDriver {
        override val profile = profile
        override suspend fun open() {}
        override suspend fun readFrame(): ThermalFrame? = null
        override suspend fun setGain(gain: GainMode) {}
        override suspend fun triggerShutter() {}
        override fun close() {}
    }
}

class CameraRegistryTest {
    private val registry = CameraDriverRegistry(listOf(ThermalMasterDriverFactory, FakeFactory))

    @Test fun resolvesEachUsbIdToItsOwnProfile() {
        assertEquals(ThermalMasterP3.profile, registry.profileFor(0x3474, 0x45A2))
        assertEquals(ThermalMasterP1.profile, registry.profileFor(0x3474, 0x45C2))
        assertEquals(FakeFactory.Hires, registry.profileFor(0x1234, 0x0001))
        assertNull(registry.profileFor(0x3474, 0xFFFF))
    }

    @Test fun usbIdsCoverEveryRegisteredCamera() =
        assertEquals(setOf(0x3474 to 0x45A2, 0x3474 to 0x45C2, 0x1234 to 0x0001), registry.usbIds.toSet())

    @Test fun profilesKeepTheirOwnNativeGeometry() {
        assertEquals(256 to 192, ThermalMasterP3.profile.width to ThermalMasterP3.profile.height)
        assertEquals(160 to 120, ThermalMasterP1.profile.width to ThermalMasterP1.profile.height)
        assertEquals(640 to 512, FakeFactory.Hires.width to FakeFactory.Hires.height)
        assertEquals(1.25f, FakeFactory.Hires.aspectRatio)
    }

    @Test fun eachProfileUsesItsOwnRadiometricEquation() {
        assertEquals(26.85, ThermalMasterP3.profile.rawToCelsius(300 * 64, GainMode.HIGH), 1e-9)
        assertEquals(-90.0, FakeFactory.Hires.rawToCelsius(1000, GainMode.HIGH), 1e-9)
    }

    @Test fun createsDriverFromTheMatchingFactory() {
        val conn = object : UsbConnection {
            override fun claimInterface(number: Int) = true
            override fun setAlternateSetting(number: Int, alternate: Int) = true
            override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int) = 0
            override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int) = 0
            override fun clearHalt(endpoint: Int) {}
            override fun close() {}
        }
        assertEquals(FakeFactory.Hires, registry.createDriver(FakeFactory.Hires, conn).profile)
        assertEquals(ThermalMasterP1.profile, registry.createDriver(ThermalMasterP1.profile, conn).profile)
    }

    @Test fun detailsDescribeTheCameraWithoutHardcodedValues() {
        val d = ConnectedCameraDetails.from(FakeFactory.Hires, CameraConnectionState.STREAMING)
        assertEquals("Fake 640", d.modelName); assertEquals("Acme", d.manufacturer)
        assertEquals("640×512", d.resolutionLabel); assertEquals(30, d.nativeFps)
        assertEquals(0x1234, d.vendorId); assertEquals("Fake driver", d.driverName)
        assertEquals(listOf(GainMode.HIGH to (-40.0..550.0)), d.gainRanges)
        assertNull(d.firmwareVersion)
        assertTrue(!d.capabilities.manualShutter)
    }

    @Test fun demoIsNeverMatchedByUsb() {
        assertNotNull(DemoProfile); assertNull(registry.profileFor(DemoProfile.vendorId, DemoProfile.productId))
    }

    @Test fun groupsModelsByManufacturer() {
        assertEquals(listOf("Thermal Master", "Acme"), registry.manufacturers)
        assertEquals(listOf(ThermalMasterP3.profile, ThermalMasterP1.profile), registry.modelsOf("Thermal Master"))
        assertEquals(listOf(FakeFactory.Hires), registry.modelsOf("Acme"))
        assertTrue(registry.modelsOf("Nobody").isEmpty())
    }

    @Test fun defaultRegistryExcludesDemo() {
        assertEquals(listOf("Thermal Master"), CameraDriverRegistry.Default.manufacturers)
        assertTrue(CameraDriverRegistry.Default.profiles.none { it.isSimulated })
    }
}
