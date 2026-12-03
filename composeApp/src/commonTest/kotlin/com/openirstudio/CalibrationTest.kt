package com.openirstudio

import com.openirstudio.core.Calibration
import com.openirstudio.core.Environment
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalibrationTest {
    @Test fun onePointShiftsOffsetOnly() {
        val c = Calibration.fromOnePoint(measuredC = 24.0, referenceC = 25.0)
        assertTrue(abs(c.apply(24.0) - 25.0) < 1e-9 && c.slope == 1.0)
    }

    @Test fun twoPointHitsBothReferences() {
        val c = assertNotNull(Calibration.fromTwoPoints(0.5, 0.0, 99.0, 100.0))
        assertTrue(abs(c.apply(0.5) - 0.0) < 1e-9 && abs(c.apply(99.0) - 100.0) < 1e-9)
    }

    @Test fun twoPointRejectsClosePoints() = assertNull(Calibration.fromTwoPoints(20.0, 20.0, 20.5, 20.5))

    @Test fun defaultsAreIdentity() {
        assertTrue(Calibration().isDefault && Environment().isDefault)
        assertTrue(abs(Environment().compensate(37.0) - 37.0) < 1e-9)
    }

    @Test fun lowEmissivityRaisesObjectTemperatureAboveAmbient() {
        val hot = Environment(emissivity = 0.3, reflectedC = 20.0).compensate(40.0)
        assertTrue(hot > 40.0)
    }
}
