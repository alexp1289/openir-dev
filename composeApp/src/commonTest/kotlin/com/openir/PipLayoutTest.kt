package com.openir

import com.openir.core.PipLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PipLayoutTest {
    private fun plan(w: Float, h: Float, clearance: Float = 0f, reserve: Float = 0f, aspect: Float = 0.75f, d: Float = 1f) =
        PipLayout.plan(w, h, d, 0f, 0f, 0f, 0f, clearance, reserve, aspect)

    @Test fun widthIsAtMostAQuarterOfTheFreeWidth() {
        val r = assertNotNull(plan(1200f, 800f, reserve = 200f))
        val free = 1200f - 200f - 2 * PipLayout.MARGIN_DP
        assertTrue(r.width <= free * PipLayout.MAX_WIDTH_FRACTION + 0.01f)
    }

    @Test fun boxKeepsTheCameraAspectRatio() {
        for (a in listOf(0.75f, 0.5625f, 1.333f)) {
            val r = assertNotNull(plan(1000f, 1400f, aspect = a))
            assertEquals(a, r.height / r.width, 0.001f)
        }
    }

    @Test fun boxShapeNeverDependsOnTheLens() {
        assertEquals(0.75f, PipLayout.boxAspect(1200f, 800f), 0.001f)
        assertEquals(4f / 3f, PipLayout.boxAspect(800f, 1200f), 0.001f)
    }

    @Test fun imageFillsTheBoxByTrimmingNotStretching() {
        for ((iw, ih) in listOf(640f to 480f, 1280f to 720f, 480f to 640f, 800f to 800f)) {
            val s = PipLayout.fillSource(iw, ih, 300f, 225f)
            assertEquals(300f / 225f, s.width / s.height, 0.01f)
            assertEquals(iw / 2f, s.center.x, 0.01f); assertEquals(ih / 2f, s.center.y, 0.01f)
            assertTrue(s.left >= 0f && s.top >= 0f && s.right <= iw + 0.01f && s.bottom <= ih + 0.01f)
        }
    }

    @Test fun widthIsExactlyAQuarterForEveryLensShape() {
        for (a in listOf(0.5625f, 0.75f, 1f, 1.333f)) {
            val r = assertNotNull(plan(2400f, 1800f, clearance = 90f, d = 2f, aspect = a))
            val free = 2400f - 2 * PipLayout.MARGIN_DP * 2f
            assertEquals(free * PipLayout.MAX_WIDTH_FRACTION, r.width, 0.01f)
            assertEquals(a, r.height / r.width, 0.001f)
        }
    }

    @Test fun staysInsideTheViewAndAboveTheHudClearance() {
        val r = assertNotNull(PipLayout.plan(1000f, 700f, 1f, 24f, 30f, 0f, 40f, 120f, 150f, 0.75f))
        assertTrue(r.left >= 24f && r.top >= 30f && r.right <= 1000f - 150f)
        assertTrue(r.bottom <= 700f - 40f - 120f, "bottom ${r.bottom} must clear the HUD")
    }

    @Test fun movesDownWhenTheHudHidesAndUpWhenItReturns() {
        val shown = assertNotNull(plan(1000f, 700f, clearance = 90f))
        val hidden = assertNotNull(plan(1000f, 700f, clearance = 0f))
        assertTrue(hidden.bottom > shown.bottom)
        assertEquals(shown.width, hidden.width, 0.01f)
    }

    @Test fun neverEndsUpLargerThanTheSpaceOrWithoutRoom() {
        val tiny = assertNotNull(plan(300f, 400f))
        assertTrue(tiny.width <= 300f - 2 * PipLayout.MARGIN_DP)
        assertNull(plan(40f, 400f))
        assertNull(plan(1000f, 100f, clearance = 90f))
        assertNull(plan(0f, 0f))
    }

    @Test fun orientationChangeJustRecomputes() {
        val portrait = assertNotNull(plan(800f, 1400f, clearance = 200f))
        val landscape = assertNotNull(plan(1400f, 800f, clearance = 90f))
        assertEquals(portrait.height / portrait.width, landscape.height / landscape.width, 0.001f)
    }
}
