package com.openirstudio

import com.openirstudio.platform.CaptureMeta
import com.openirstudio.platform.CaptureMetaJson
import com.openirstudio.platform.CaptureNames
import com.openirstudio.platform.StoredFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CaptureNamesTest {
    @Test fun sanitizeReplacesInvalidAndStripsExtension() {
        assertEquals("a_b_c_d_e_f_g_h_i", CaptureNames.sanitize("a/b\\c:d*e?f\"g<h>i", "png").replace('|', '_'))
        assertEquals("board", CaptureNames.sanitize("board.png", "png"))
        assertEquals("x_y", CaptureNames.sanitize("  x|y. ", "mp4"))
    }

    @Test fun tagChipsToggle() {
        val n = CaptureNames.toggleTag("OpenIR_1", "Board / PCB")
        assertEquals("OpenIR_1_Board-PCB", n)
        assertEquals("OpenIR_1", CaptureNames.toggleTag(n, "Board / PCB"))
    }

    @Test fun metaJsonRoundTrip() {
        val m = CaptureMeta(listOf("Before", "Short / Hot Spot"), "Q3 \"hot\"\\ line")
        assertEquals(m, CaptureMetaJson.decode(CaptureMetaJson.encode(m)))
        assertTrue(CaptureMetaJson.decode("garbage").isEmpty)
    }

    @Test fun filterMatchesNameTagNote() {
        val f = StoredFile("1", "OpenIR_1.png", false, 1, 1, CaptureMeta(listOf("Automotive"), "alternator diode"))
        assertTrue(CaptureNames.matches(f, "automo"))
        assertTrue(CaptureNames.matches(f, "diode alt"))
        assertTrue(CaptureNames.matches(f, "openir_1"))
        assertTrue(!CaptureNames.matches(f, "pcb"))
    }
}
