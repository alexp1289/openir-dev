package com.openir

import com.openir.core.BaselineDelta
import com.openir.core.TempUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BaselineDeltaTest {
    @Test fun diffIsNowMinusBaselineAndReportsPeak() {
        val out = FloatArray(3)
        val peak = BaselineDelta.diff(floatArrayOf(25f, 20f, 18f), floatArrayOf(20f, 20f, 21f), out)
        assertEquals(listOf(5f, 0f, -3f), out.toList()); assertEquals(5f, peak)
    }

    @Test fun halfRangeHasAFloorSnapsFirstThenSmooths() {
        assertEquals(BaselineDelta.MIN_HALF_C, BaselineDelta.nextHalf(0f, 0.2f))
        assertEquals(8f, BaselineDelta.nextHalf(0f, 8f))
        val n = BaselineDelta.nextHalf(8f, 2f)
        assertTrue(n < 8f && n > 2f)
    }

    @Test fun zeroChangeMapsToMiddleOfPaletteAndExtremesToEnds() {
        val lut = IntArray(256) { it }
        val out = IntArray(3)
        BaselineDelta.colorize(floatArrayOf(0f, 4f, -4f), 4f, lut, out)
        assertTrue(out[0] in 127..128); assertEquals(255, out[1]); assertEquals(0, out[2])
    }

    @Test fun signedTextUsesDifferenceConversion() {
        assertEquals("+2.0°C", BaselineDelta.signed(TempUnit.CELSIUS, 2.0, 1))
        assertEquals("-3.6°F", BaselineDelta.signed(TempUnit.FAHRENHEIT, -2.0, 1))
    }
}
