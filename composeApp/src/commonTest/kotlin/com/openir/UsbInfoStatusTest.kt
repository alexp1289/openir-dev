package com.openir

import com.openir.device.CameraConnectionState
import com.openir.device.CameraDriverRegistry
import com.openir.device.ConnectedCameraDetails
import com.openir.diag.UsbConfigInfo
import com.openir.diag.UsbDeviceInfo
import com.openir.ui.CameraDot
import com.openir.ui.usbInfoStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class UsbInfoStatusTest {
    private fun dev(vid: Int, pid: Int, permission: Boolean = true) =
        UsbDeviceInfo("d", vid, pid, "Cam", "Maker", "1.0", 0, 0, 0, permission, listOf<UsbConfigInfo>())
    private val p3 = CameraDriverRegistry.Default.profiles.first { it.vendorId == 0x3474 && it.productId == 0x45A2 }
    private fun details(state: CameraConnectionState) = ConnectedCameraDetails.from(p3, state)

    @Test fun redWhenNothingAttached() = assertEquals(CameraDot.DISCONNECTED, usbInfoStatus(emptyList(), null, true).first)
    @Test fun amberForUnrecognizedDevice() = assertEquals(CameraDot.CHECKING, usbInfoStatus(listOf(dev(0x1234, 1)), null, false).first)
    @Test fun amberWhileWaitingForPermission() {
        val (dot, h) = usbInfoStatus(listOf(dev(0x3474, 0x45A2, permission = false)), null, true)
        assertEquals(CameraDot.CHECKING, dot); assertEquals("Waiting for USB Permission", h.title)
    }
    @Test fun amberWhileConnecting() = assertEquals(CameraDot.CHECKING, usbInfoStatus(listOf(dev(0x3474, 0x45A2)), details(CameraConnectionState.CONNECTING), true).first)
    @Test fun greenOnlyWhenMatchingCameraStreams() {
        assertEquals(CameraDot.CONNECTED, usbInfoStatus(listOf(dev(0x3474, 0x45A2)), details(CameraConnectionState.STREAMING), true).first)
        assertEquals(CameraDot.CHECKING, usbInfoStatus(listOf(dev(0x1234, 1)), details(CameraConnectionState.STREAMING), true).first)
    }
}
