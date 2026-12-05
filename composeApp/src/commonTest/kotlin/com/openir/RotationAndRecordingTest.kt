package com.openir

import com.openir.core.Orientation
import com.openir.core.Rotation
import com.openir.settings.AppSettings
import com.openir.ui.shouldStopRecording
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RotationAndRecordingTest {
    @Test fun rotationPersistsAcrossRestartAndReconnect() {
        val store = MapSettings()
        val s = AppSettings(store)
        s.activateCamera("cam-a", simulated = false)
        s.setOrientation(Orientation(Rotation.R90, mirrorH = true))
        // Unplug -> Demo -> replug: the real camera's own value comes back, Demo keeps its own.
        s.activateCamera("demo", simulated = true); assertEquals(0, s.rotationDeg)
        s.activateCamera("cam-a", simulated = false)
        assertEquals(Orientation(Rotation.R90, mirrorH = true), s.orientation)
        // App restart: a new AppSettings over the same store.
        val restarted = AppSettings(store)
        restarted.activateCamera("cam-a", simulated = false)
        assertEquals(90, restarted.rotationDeg); assertTrue(restarted.mirrorH)
        restarted.activateCamera("cam-b", simulated = false); assertEquals(0, restarted.rotationDeg)
    }

    @Test fun everyRotationIsSavedAndRestored() = Rotation.entries.forEach { r ->
        val store = MapSettings()
        AppSettings(store).apply { activateCamera("c", false); setOrientation(Orientation(r)) }
        assertEquals(r.degrees, AppSettings(store).apply { activateCamera("c", false) }.rotationDeg)
    }

    @Test fun savedFramesUseTheRotatedSizeAndPixels() {
        // Snapshots / videos are built from the oriented matrix: a 90/270 turn swaps width and height and moves every pixel.
        val w = 4; val h = 3
        val src = IntArray(w * h) { it }
        for (r in Rotation.entries) {
            val o = Orientation(r); val (dw, dh) = o.displaySize(w, h)
            val out = o.apply(src, w, h)
            assertEquals(dw * dh, out.size)
            assertEquals(r == Rotation.R90 || r == Rotation.R270, dw == h && dh == w)
            for (y in 0 until h) for (x in 0 until w) { val (dx, dy) = o.toDisplay(x, y, w, h); assertEquals(src[y * w + x], out[dy * dw + dx]) }
        }
    }

    @Test fun recordingIsFinalisedWhenItsCameraIsGone() {
        assertFalse(shouldStopRecording(null, null))                 // not recording
        assertFalse(shouldStopRecording("cam-a", "cam-a"))           // same camera (also a watchdog reset)
        assertTrue(shouldStopRecording("cam-a", "demo"))             // unplug -> Demo Mode
        assertTrue(shouldStopRecording("cam-a", null))               // unplug -> Idle
        assertTrue(shouldStopRecording("cam-a", "cam-b"))            // swap
    }
}
