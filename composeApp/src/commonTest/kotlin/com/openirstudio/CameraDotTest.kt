package com.openirstudio

import com.openirstudio.device.CameraConnectionState
import com.openirstudio.ui.CameraDot
import com.openirstudio.ui.cameraDot
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraDotTest {
    @Test fun greenOnlyWhileARealCameraStreams() = assertEquals(CameraDot.CONNECTED, cameraDot(CameraConnectionState.STREAMING))
    @Test fun amberWhileDetectedOrConnecting() {
        assertEquals(CameraDot.CHECKING, cameraDot(CameraConnectionState.DETECTED)); assertEquals(CameraDot.CHECKING, cameraDot(CameraConnectionState.CONNECTING))
    }
    @Test fun redWhenNoPhysicalCameraIsAttached() = assertEquals(CameraDot.DISCONNECTED, cameraDot(null))
}
