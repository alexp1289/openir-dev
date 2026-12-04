package com.openirstudio

import com.openirstudio.device.thermalmaster.ThermalMasterProtocol as P
import kotlin.test.Test
import kotlin.test.assertEquals

class ProtocolTest {
    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    // Vectors captured from the vendor application (public protocol notes).
    @Test fun commandsMatchCapturedBytes() {
        assertEquals("0101810001000000000000001e0000004f90", P.readRegister(0x01, 30).hex())
        assertEquals("0101810002000000000000000c0000001f63", P.readRegister(0x02, 12).hex())
        assertEquals("012f81000000000000000000010000004930", P.startStream().hex())
        assertEquals("012f41000000000000000000000000003c3a", P.setGain(false).hex())
        assertEquals("012f41000100000000000000000000004939", P.setGain(true).hex())
        assertEquals("01364300000000000000000000000000cd0b", P.shutter().hex())
    }

    @Test fun frameGeometry() {
        assertEquals(197_632, P.frameBytes(256, 192))
        assertEquals(77_440, P.frameBytes(160, 120))
        assertEquals(194 * 256, P.thermalWordOffset(256, 192))
    }

    @Test fun rawConversion() {
        assertEquals(0.0, P.rawToCelsius(P.celsiusToRaw(0.0)), 0.02)
        assertEquals(26.85, P.rawToCelsius(300 * 64), 1e-9)
    }
}
