package com.openirstudio

import com.openirstudio.device.CameraStatus
import com.openirstudio.diag.UsbConfigInfo
import com.openirstudio.diag.UsbDeviceInfo
import com.openirstudio.diag.UsbEndpointInfo
import com.openirstudio.diag.UsbInterfaceInfo
import com.openirstudio.diag.buildUsbReport
import com.openirstudio.diag.matchBadge
import com.openirstudio.diag.summarizeDescriptors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsbInspectionTest {
    private fun device(vid: Int, pid: Int, vararg classes: Int, permission: Boolean = true, raw: ByteArray? = null) = UsbDeviceInfo(
        "/dev/bus/usb/001/002", vid, pid, "Cam", "Maker", "1.0", 0, 0, 0, permission,
        listOf(UsbConfigInfo(1, null, 100, classes.mapIndexed { i, c -> UsbInterfaceInfo(i, 0, c, 0, 0, null, listOf(UsbEndpointInfo(0x81, true, "BULK", 512, 0))) })),
        raw,
    )

    @Test fun matchesKnownProfileUnrecognizedCameraAndNonCamera() {
        assertEquals("Thermal Master P1", matchBadge(device(0x3474, 0x45C2, 0xFF)))
        assertEquals("Unrecognized IR Camera", matchBadge(device(0x1234, 0x0001, 0x0E)))
        assertEquals("Unrecognized IR Camera", matchBadge(device(0x1234, 0x0001, 0xFF)))
        assertEquals("Not an IR Camera (Storage/HID/Hub)", matchBadge(device(0x1234, 0x0001, 0x08, 0x03)))
    }

    @Test fun summarizesUvcFramesAndExtensionUnits() {
        val raw = byteArrayOf(
            9, 4, 0, 0, 0, 0x0E, 1, 0, 0, // interface 0: VideoControl
            0x18, 0x24, 0x06, 3, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 0, 0, 0, 0, // extension unit
            9, 4, 1, 0, 0, 0x0E, 2, 0, 0, // interface 1: VideoStreaming
            30, 0x24, 5, 1, 0, 0x00, 0x01, 0xC0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // frame 256x192
        )
        val s = summarizeDescriptors(raw).joinToString("\n")
        assertTrue("256x192" in s, s)
        assertTrue("04030201-0605-0807-090a-0b0c0d0e0f10" in s, s)
    }

    @Test fun malformedDescriptorsDoNotThrow() { summarizeDescriptors(byteArrayOf(9, 4, 1)); summarizeDescriptors(ByteArray(0)) }

    @Test fun reportOmitsSerialAndSkipsRawWithoutPermission() {
        val r = buildUsbReport(listOf("Open IR Studio 0"), "FEATURE_USB_HOST: true", true, listOf(device(0x3474, 0x45A2, 0xFF, permission = false)), CameraStatus.Idle, null)
        assertTrue("Thermal Master P3" in r && "Candidate CameraDeviceProfile Summary" in r)
        assertTrue("skipped (USB permission not granted)" in r)
        assertFalse("serial" in r.lowercase())
    }

    @Test fun desktopReportExplainsAndroidOnly() {
        val r = buildUsbReport(listOf("env"), "host", false, emptyList(), CameraStatus.Idle, null)
        assertTrue("only available on Android" in r)
    }
}
