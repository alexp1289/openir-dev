package com.openirstudio

import com.openirstudio.device.CameraConnectionState
import com.openirstudio.device.CameraCapabilities
import com.openirstudio.device.ConnectedCameraDetails
import com.openirstudio.ui.cameraHeadline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CameraHeadlineTest {
    private fun details(state: CameraConnectionState) = ConnectedCameraDetails(
        modelName = "Test Cam", manufacturer = "Acme", vendorId = 1, productId = 2, width = 256, height = 192, nativeFps = 25,
        gainRanges = emptyList(), capabilities = CameraCapabilities(manualShutter = false, gainSwitching = false), autoNucIntervalSeconds = null,
        driverName = "d", protocolName = "p", connectionState = state,
    )

    @Test fun redWhenNoCamera() {
        val h = cameraHeadline(null, demoMode = true)
        assertEquals("No Camera Connected", h.title)
        assertTrue(h.subtitle.startsWith("Plug in a supported thermal camera via USB."))
    }
    @Test fun amberConnectingAndPausedInDemo() {
        val d = details(CameraConnectionState.CONNECTING)
        assertEquals("Connecting to Camera...", cameraHeadline(d, false).title)
        assertEquals("${d.modelName} · Initializing stream", cameraHeadline(d, false).subtitle)
        assertEquals("${d.modelName} · Paused in Demo Mode", cameraHeadline(details(CameraConnectionState.DETECTED), true).subtitle)
    }
    @Test fun greenStreaming() {
        val d = details(CameraConnectionState.STREAMING)
        val h = cameraHeadline(d, false)
        assertEquals("Connected to Camera", h.title)
        assertEquals("${d.modelName} · ${d.resolutionLabel} · ${d.nativeFps} Hz · Tap for details", h.subtitle)
    }
}
