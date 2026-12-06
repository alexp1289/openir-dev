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
        assertEquals(-18.0, low(14800), 1e-9); assertEquals(3.0, low(15050), 1e-9)
        assertEquals(20.0, low(15350), 1e-9); assertEquals(34.5, low(22268), 1e-9)
        // settled readings of the sweep land near their targets
        assertTrue(low(14972) in -5.0..4.0 && low(15136) in 3.0..12.0 && low(15472) in 20.0..21.0)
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
