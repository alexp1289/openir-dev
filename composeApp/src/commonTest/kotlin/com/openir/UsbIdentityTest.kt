package com.openir

import com.openir.device.CameraConnectionState
import com.openir.device.CameraDriverRegistry
import com.openir.device.UsbIdentity
import com.openir.device.sanitizeUsbSerial
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsbIdentityTest {
    @Test fun sanitizesFirmwarePadding() {
        assertEquals("P3025043EG090900549", sanitizeUsbSerial("P3025043EG090900549 ?  "))
        assertEquals("ABC-1_2", sanitizeUsbSerial("  ABC-1_2\u0000garbage"))
        assertNull(sanitizeUsbSerial(" ? "))
        assertNull(sanitizeUsbSerial(null))
    }

    private fun details() = CameraDriverRegistry.Default.profileFor(0x3474, 0x45A2)!!.let {
        com.openir.device.ConnectedCameraDetails.from(it, CameraConnectionState.STREAMING)
    }

    @Test fun fallsBackToUsbDescriptors() {
        val d = details().withUsbIdentity(UsbIdentity("P3025043EG090900549 ?  ", "2.00"))
        assertEquals("P3025043EG090900549", d.serialNumber)
        assertEquals("2.00 (USB)", d.firmwareVersion)
    }

    @Test fun driverValuesWinOverFallback() {
        val d = details().copy(firmwareVersion = "V1.2.3", serialNumber = "DRV123").withUsbIdentity(UsbIdentity("OTHER", "2.00"))
        assertEquals("V1.2.3", d.firmwareVersion)
        assertEquals("DRV123", d.serialNumber)
    }
}
