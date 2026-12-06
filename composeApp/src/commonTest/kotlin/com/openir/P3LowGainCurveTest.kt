package com.openir

import com.openir.device.GainMode
import com.openir.device.thermalmaster.p3.ThermalMasterP3
import com.openir.device.thermalmaster.p1.ThermalMasterP1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class P3LowGainCurveTest {
    private val p3 = ThermalMasterP3.profile
    private fun low(raw: Int) = p3.rawToCelsius(raw, GainMode.LOW)

    @Test fun anchorsMatchTheMeasuredSweep() {
        assertEquals(-22.0, low(14520), 1e-9); assertEquals(-18.0, low(14800), 1e-9); assertEquals(3.0, low(15050), 1e-9)
        assertEquals(20.0, low(15296), 1e-9); assertEquals(34.5, low(15500), 1e-9)
    }

    @Test fun outdoorFaceReadsAsSkinNotAsAHotObject() {
        assertTrue(low(15472) in 32.0..34.5 && low(15528) in 34.5..37.0 && low(15184) in 11.0..20.0 && low(15400) in 20.0..34.5)
    }

    /**
     * Regression pin for the fw 00.00.02.18 drywall + face sweep (raw 15208..15488). The capture had no temperature reference, so these
     * values are NOT ground truth: they only guard against anchor edits silently shifting this range. Update deliberately when a
     * reference-verified Low-Gain sweep (or the flash NUC_T table) replaces the provisional anchors.
     */
    @Test fun fw00_00_02_18SweepRangeIsPinned() {
        assertEquals(13.9, low(15208), 0.1)  // sweep minimum (interior drywall), ~13.92 C
        assertEquals(33.6, low(15488), 0.1)  // sweep maximum (face), ~33.65 C
    }

    @Test fun extensionsContinueAtTheTypicalSlope() {
        assertEquals(34.5 + 135 / 13.5, low(15500 + 135), 1e-9)
        assertEquals(550.0, low(15500 + (516 * 13.5).toInt() + 100)) // clamped at the rated maximum
        assertEquals(-22.0 - 135 / 13.5, low(14520 - 135), 1e-9)
    }

    @Test fun curveIsMonotoneAndBounded() {
        var prev = Double.NEGATIVE_INFINITY
        for (r in 0..65535 step 7) { val t = low(r); assertTrue(t >= prev && t.isFinite() && t in -273.15..550.0, "raw $r -> $t"); prev = t }
        assertTrue(low(65535) <= 550.0 && low(0) >= -273.15)
    }

    @Test fun highGainAndOtherModelsAreUntouched() {
        assertEquals(20.6, p3.rawToCelsius(18800, GainMode.HIGH), 0.01)
        assertEquals(20.6, ThermalMasterP1.profile.rawToCelsius(18800, GainMode.LOW), 0.01)
    }
}
