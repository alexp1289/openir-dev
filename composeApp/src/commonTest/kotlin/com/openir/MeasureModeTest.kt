package com.openir

import com.openir.core.HudLayout
import com.openir.core.MeasureMode
import com.openir.core.MeasureTool
import kotlin.test.Test
import kotlin.test.assertEquals

class MeasureModeTest {
    @Test fun modeIsDerivedFromTheSpotsSwitchAndTheTool() {
        assertEquals(MeasureMode.OFF, MeasureMode.of(false, MeasureTool.SPOT))
        assertEquals(MeasureMode.OFF, MeasureMode.of(false, MeasureTool.LINE), "a leftover Line tool is ignored while measuring is off")
        assertEquals(MeasureMode.SPOT, MeasureMode.of(true, MeasureTool.SPOT))
        assertEquals(MeasureMode.LINE, MeasureMode.of(true, MeasureTool.LINE))
        assertEquals(MeasureMode.SPOT, MeasureMode.of(true, MeasureTool.LINE, spot2Enabled = true), "the S2 flow has no line tool")
    }

    @Test fun tappingTheLitButtonTurnsMeasuringOffAndTheOtherSwitches() {
        assertEquals(MeasureMode.SPOT, MeasureMode.afterTap(MeasureMode.OFF, MeasureMode.SPOT))
        assertEquals(MeasureMode.LINE, MeasureMode.afterTap(MeasureMode.OFF, MeasureMode.LINE))
        assertEquals(MeasureMode.LINE, MeasureMode.afterTap(MeasureMode.SPOT, MeasureMode.LINE))
        assertEquals(MeasureMode.SPOT, MeasureMode.afterTap(MeasureMode.LINE, MeasureMode.SPOT))
        assertEquals(MeasureMode.OFF, MeasureMode.afterTap(MeasureMode.SPOT, MeasureMode.SPOT))
        assertEquals(MeasureMode.OFF, MeasureMode.afterTap(MeasureMode.LINE, MeasureMode.LINE))
    }

    @Test fun labelsAreShortPlainWords() {
        assertEquals(listOf("Off", "Spot", "Line"), MeasureMode.entries.map { it.label })
    }

    @Test fun aSpotLinePairIsNeverSplitAcrossRows() {
        // "S" starts a pair with the item after it.
        val items = listOf("a", "b", "c", "d", "S", "L", "e", "f", "g")
        for (perRow in 3..8) {
            val rows = HudLayout.chunkKeepingPairs(items, perRow) { it == "S" }
            assertEquals(items, rows.flatten(), "order and content are kept (perRow=$perRow)")
            assertEquals(true, rows.all { it.size <= perRow }, "no row is too wide (perRow=$perRow)")
            val s = rows.first { "S" in it }
            assertEquals(true, "L" in s && s.indexOf("L") == s.indexOf("S") + 1, "Spot and Line stay together (perRow=$perRow)")
        }
    }

    @Test fun singleRowKeepsEverythingTogether() {
        assertEquals(listOf(listOf(1, 2, 3)), HudLayout.chunkKeepingPairs(listOf(1, 2, 3), 5) { it == 2 })
        assertEquals(emptyList(), HudLayout.chunkKeepingPairs(emptyList<Int>(), 5) { false })
    }
}
