package com.openir

import com.openir.device.CameraConnectionState
import com.openir.ui.CameraDot
import com.openir.ui.cameraDot
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraDotTest {
    @Test fun greenOnlyWhileARealCameraStreams() = assertEquals(CameraDot.CONNECTED, cameraDot(CameraConnectionState.STREAMING))
    @Test fun amberWhileDetectedOrConnecting() {
        assertEquals(CameraDot.CHECKING, cameraDot(CameraConnectionState.DETECTED)); assertEquals(CameraDot.CHECKING, cameraDot(CameraConnectionState.CONNECTING))
    }
    @Test fun redWhenNoPhysicalCameraIsAttached() = assertEquals(CameraDot.DISCONNECTED, cameraDot(null))
}
