package com.openirstudio

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.openirstudio.ui.clampSpotToVisible
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpotClampTest {
    // Portrait phone: 1080 px wide view, image fills the full width (4:3 -> 1080 x 810), scale bar reserve 288 px.
    private val dst = Rect(Offset(0f, 500f), Size(1080f, 810f))

    @Test fun spotUnderScaleBarIsPulledLeft() {
        val (x, y) = clampSpotToVisible(255, 100, dst, 1080f, 288f, 256, 192)
        val screenX = dst.left + (x + 0.5f) / 256f * dst.width
        assertTrue(screenX <= 1080f - 288f, "x=$x maps to $screenX which is under the bar")
        assertEquals(100, y)
    }

    @Test fun spotClearOfBarIsUntouched() = assertEquals(40 to 60, clampSpotToVisible(40, 60, dst, 1080f, 288f, 256, 192))

    @Test fun noReserveKeepsFullWidth() = assertEquals(255 to 191, clampSpotToVisible(255, 191, dst, 1080f, 0f, 256, 192))
}
