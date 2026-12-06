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
        assertEquals(20.0, low(15296), 1e-9); assertEquals(34.0, low(15416), 1e-9)
    }

    @Test fun outdoorFaceReadsAsSkinNotAsAHotObject() {
        assertTrue(low(15416) in 33.0..35.0)
    }

    @Test fun extensionsContinueAtTheTypicalSlope() {
        assertEquals(34.0 + 135 / 13.5, low(15416 + 135), 1e-9)
        assertEquals(550.0, low(15416 + (516 * 13.5).toInt() + 100)) // clamped at the rated maximum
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
