package com.openir

import com.openir.device.thermalmaster.ThermalMasterDiagnostics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The LOW-gain raw-vs-info-line sampler keeps the session extremes and a bounded spread; it never rolls old samples off. */
class ThermalMasterExtremaTest {
    private var now = 0L
    private fun lines(d: ThermalMasterDiagnostics) = d.report("3474:45A2", "Low Gain").filter { it.trimStart().let { l -> l.startsWith("LOWEST") || l.startsWith("spread") || l.startsWith("HIGHEST") } }

    @Test fun highGainSamplesAreIgnored() {
        val d = ThermalMasterDiagnostics { now }
        d.onExtrema("HIGH", 18800, 18800, 18000, 18000)
        assertEquals(0, lines(d).size)
    }

    @Test fun coldestAndHottestSurviveALongWalkAfterwards() {
        val d = ThermalMasterDiagnostics { now }
        repeat(3) { d.onExtrema("LOW", 15300, 20000, 14840, 19000) } // freezer first (a few consecutive frames)
        repeat(600) { now += 1000; d.onExtrema("LOW", 15252 + it % 3, 21000, 15200, 20500) } // long stay at room temperature
        repeat(3) { d.onExtrema("LOW", 16100, 25000, 15250, 21000) } // hot water last
        repeat(600) { now += 1000; d.onExtrema("LOW", 15260, 21000, 15250, 21000) }
        val l = lines(d)
        assertTrue(l.first().contains("LOWEST") && l.first().contains("raw=14840"), l.toString())
        assertTrue(l.last().contains("HIGHEST") && l.last().contains("raw=16100"), l.toString())
    }

    @Test fun spreadIsBucketedAndCapped() {
        val d = ThermalMasterDiagnostics { now }
        for (raw in 14000..20000 step 10) { now += 1000; d.onExtrema("LOW", raw, raw, raw, raw) }
        val l = lines(d)
        assertEquals(12, l.size, "lowest + 10 spread + highest: $l")
        assertTrue(l.first().contains("raw=14010") && l.last().contains("raw=20000"))
        val d2 = ThermalMasterDiagnostics { now }
        for (raw in 15000..15020) d2.onExtrema("LOW", raw, raw, raw, raw) // all inside one 25-count step
        assertEquals(2, lines(d2).size, "dedup within a bucket: ${lines(d2)}")
    }

    @Test fun aSingleFrameHotPixelIsReportedButNeverBecomesTheSessionMaximum() {
        val d = ThermalMasterDiagnostics { now }
        repeat(5) { now += 40; d.onExtrema("LOW", 15500 + it, 15500, 15184, 15184) }
        now += 40; d.onExtrema("LOW", 21912, 21912, 15184, 15184) // one-frame spike
        repeat(5) { now += 40; d.onExtrema("LOW", 15510, 15510, 15184, 15184) }
        val l = lines(d)
        assertTrue(l.last().contains("HIGHEST") && l.last().contains("raw=15510"), l.toString())
        assertTrue(d.report("3474:45A2", "Low Gain").any { it.contains("single-frame HIGH") && it.contains("raw=21912") })
    }

    @Test fun aRealRiseConfirmedByTheNextFrameIsKept() {
        val d = ThermalMasterDiagnostics { now }
        repeat(3) { d.onExtrema("LOW", 15300, 15300, 15200, 15200) }
        repeat(3) { d.onExtrema("LOW", 16000, 16000, 15200, 15200) }
        assertTrue(lines(d).last().contains("raw=16000"))
    }
}
