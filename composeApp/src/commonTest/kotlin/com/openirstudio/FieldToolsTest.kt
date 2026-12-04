package com.openirstudio

import com.openirstudio.core.Orientation
import com.openirstudio.core.RadiometricSidecar
import com.openirstudio.core.SpotDelta
import com.openirstudio.core.TempUnit
import com.openirstudio.core.ThresholdAlarm
import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.device.UsbDeviceDescriptor
import com.openirstudio.diag.buildUnknownDeviceReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FieldToolsTest {
    @Test fun deltaIsAbsoluteAndSymmetric() {
        assertEquals(12.5, SpotDelta.delta(30.0, 42.5), 1e-9); assertEquals(12.5, SpotDelta.delta(42.5, 30.0), 1e-9)
        assertEquals(0.0, SpotDelta.delta(21.0, 21.0), 1e-9)
    }

    @Test fun deltaFormatsAsADifferenceNotAnAbsoluteTemperature() {
        assertEquals("10.0°C", SpotDelta.format(TempUnit.CELSIUS, 10.0, 1))
        assertEquals("18.0°F", SpotDelta.format(TempUnit.FAHRENHEIT, 10.0, 1))   // no +32 offset
        assertEquals("10.0 K", SpotDelta.format(TempUnit.KELVIN, 10.0, 1))
        assertEquals("10°C", SpotDelta.format(TempUnit.CELSIUS, 10.04, 0))
    }

    @Test fun highAlarmTripsAtLimitAndClearsWithHysteresis() {
        val a = ThresholdAlarm(hysteresisC = 1.0)
        assertFalse(a.update(80.0, 20.0, 85.0, null)); assertFalse(a.highActive)
        assertTrue(a.update(85.0, 20.0, 85.0, null)); assertTrue(a.highActive)             // rising edge
        assertFalse(a.update(85.5, 20.0, 85.0, null)); assertTrue(a.highActive)            // still active, no new edge
        a.update(84.5, 20.0, 85.0, null); assertTrue(a.highActive)                        // inside the hysteresis band
        a.update(83.9, 20.0, 85.0, null); assertFalse(a.highActive)                       // cleared
    }

    @Test fun lowAlarmAndDisabledLimits() {
        val a = ThresholdAlarm(hysteresisC = 1.0)
        assertTrue(a.update(50.0, 4.0, null, 5.0)); assertTrue(a.lowActive); assertFalse(a.highActive)
        a.update(50.0, 5.5, null, 5.0); assertTrue(a.lowActive)
        a.update(50.0, 6.1, null, 5.0); assertFalse(a.lowActive)
        a.update(500.0, -50.0, null, null); assertFalse(a.highActive || a.lowActive)       // disabled limits never trip
    }

    @Test fun sidecarCarriesCelsiusDimensionsEmissivityAndCamera() {
        val info = RadiometricSidecar.Info("thermalmaster-p3", "Thermal Master P3", "Thermal Master", 0x3474, 0x45A2, "High Gain", 3, 2,
            Orientation(com.openirstudio.core.Rotation.R90, mirrorH = true), 0.8, 20.0, 1.0, 50.0, 1.0, 0.5, "1.2.3", "2026-01-01T00:00:00Z")
        val json = RadiometricSidecar.encode(info, doubleArrayOf(20.0, 21.5, 22.25, -3.0, 0.0, 100.0))
        assertTrue("\"format\": \"openir-radiometric\"" in json)
        assertTrue("\"width\": 3" in json && "\"height\": 2" in json)
        assertTrue("\"emissivity\": 0.80" in json)
        assertTrue("\"model\": \"Thermal Master P3\"" in json && "\"vid\": \"0x3474\"" in json && "\"pid\": \"0x45A2\"" in json)
        assertTrue("\"rotationDegrees\": 90" in json && "\"mirrorHorizontal\": true" in json)
        assertTrue("\"celsius\": [20.00,21.50,22.25,-3.00,0.00,100.00]" in json)
        assertTrue("\"minC\": -3.00" in json && "\"maxC\": 100.00" in json)
    }

    @Test fun sidecarRejectsAMatrixThatDoesNotMatchTheDimensions() {
        val info = RadiometricSidecar.Info("x", "X", "M", 1, 2, "g", 2, 2, Orientation(), 0.95, 20.0, 1.0, 50.0, 1.0, 0.0, "v", "t")
        assertFailsWith<IllegalArgumentException> { RadiometricSidecar.encode(info, DoubleArray(3)) }
    }

    @Test fun unknownDeviceReportHasVidPidNameAndGuidance() {
        val d = UsbDeviceDescriptor(0x1234, 0xABCD, "USB device", null, setOf(0x0E, 0xFF), "Acme Thermal X", "Acme")
        assertTrue(d.looksLikeImagingDevice)
        val r = buildUnknownDeviceReport(d, listOf("OpenIR test"), CameraDriverRegistry.Default.profiles)
        assertTrue("VID:PID 1234:ABCD" in r && "Acme Thermal X · Acme" in r && "0x0E (video)" in r && "no driver" in r)
        assertTrue("Thermal Master P3" in r, "lists the registered cameras for comparison")
    }

    @Test fun onlyImagingLikeDevicesAreFlagged() {
        assertFalse(UsbDeviceDescriptor(1, 1, "kbd", null, setOf(0x03)).looksLikeImagingDevice)   // HID
        assertFalse(UsbDeviceDescriptor(1, 1, "hub", null, setOf(0x09)).looksLikeImagingDevice)
        assertFalse(UsbDeviceDescriptor(1, 1, "unknown", null).looksLikeImagingDevice)
        assertTrue(UsbDeviceDescriptor(1, 1, "cam", null, setOf(0x06)).looksLikeImagingDevice)
    }
}
