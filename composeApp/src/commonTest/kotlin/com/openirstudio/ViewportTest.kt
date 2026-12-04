package com.openirstudio

import androidx.compose.ui.geometry.Offset
import com.openirstudio.settings.ScalingMode
import com.openirstudio.ui.planScale
import com.openirstudio.ui.sensorToView
import com.openirstudio.ui.viewToSensor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewportTest {
    private val sensors = listOf(256 to 192, 160 to 120, 320 to 240, 640 to 512)
    private val views = listOf(1920f to 1080f, 1080f to 2340f, 2340f to 1080f, 500f to 500f, 3840f to 600f)

    @Test fun fitsInsideViewWithExactAspectAndCentering() {
        for ((sw, sh) in sensors) for ((vw, vh) in views) {
            val dst = planScale(vw, vh, 1f, sw, sh, ScalingMode.AUTO, false).dst
            assertTrue(abs(dst.width / dst.height - sw.toFloat() / sh) < 1e-3f, "aspect $sw x $sh in $vw x $vh")
            assertTrue(dst.left >= -0.01f && dst.top >= -0.01f && dst.right <= vw + 0.01f && dst.bottom <= vh + 0.01f)
            assertTrue(abs(dst.left - (vw - dst.right)) < 0.01f && abs(dst.top - (vh - dst.bottom)) < 0.01f, "centered")
            assertTrue(abs(dst.width - vw) < 0.01f || abs(dst.height - vh) < 0.01f, "touches the limiting edge")
        }
    }

    @Test fun swappingCameraAtSameWindowReplansViewport() {
        val p3 = planScale(1000f, 800f, 1f, 256, 192, ScalingMode.AUTO, false).dst
        val hi = planScale(1000f, 800f, 1f, 640, 512, ScalingMode.AUTO, false).dst
        assertEquals(1000f, p3.width, 0.01f); assertEquals(750f, p3.height, 0.01f)   // 4:3 -> pillar/letterbox
        assertEquals(1000f, hi.width, 0.01f); assertEquals(800f, hi.height, 0.01f)   // 5:4 fills a 5:4 window exactly
    }

    @Test fun viewSensorMappingRoundTripsAtAnyResolution() {
        for ((sw, sh) in sensors) for ((vw, vh) in views) {
            val plan = planScale(vw, vh, 1f, sw, sh, ScalingMode.AUTO, false)
            for ((x, y) in listOf(0 to 0, sw - 1 to sh - 1, sw / 2 to sh / 2, 3 to sh - 2)) {
                assertEquals(x to y, plan.viewToSensor(plan.sensorToView(x, y, sw, sh), sw, sh), "$sw x $sh pixel ($x,$y) in $vw x $vh")
            }
        }
    }

    @Test fun barsAreOutsideTheSensor() {
        val plan = planScale(1000f, 1000f, 1f, 256, 192, ScalingMode.AUTO, false) // letterboxed vertically
        assertNull(plan.viewToSensor(Offset(500f, 5f), 256, 192))
        assertEquals(0 to 0, plan.viewToSensor(Offset(plan.dst.left + 0.1f, plan.dst.top + 0.1f), 256, 192))
    }
}
