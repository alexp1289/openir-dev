package com.openir

import com.openir.core.AutoSpan
import com.openir.core.TempUnit
import com.openir.settings.AppSettings
import com.russhwolf.settings.MapSettings
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AutoSpanTest {
    private fun near(a: Float, b: Float) = assertTrue(abs(a - b) < 1e-4f, "$a != $b")

    @Test fun expandsSymmetricallyAroundMidpoint() {
        val (lo, hi) = AutoSpan.displayBounds(24.0f, 25.0f, 3.0f, locked = false)
        near(lo, 23.0f); near(hi, 26.0f); near(hi - lo, 3.0f); near((lo + hi) / 2f, 24.5f)
    }

    @Test fun passesThroughWhenSpreadAtOrAboveFloor() {
        assertEquals(20f to 30f, AutoSpan.displayBounds(20f, 30f, 3f, locked = false))
        assertEquals(20f to 23f, AutoSpan.displayBounds(20f, 23f, 3f, locked = false))
    }

    @Test fun offFloorPassesThrough() = assertEquals(24f to 24.5f, AutoSpan.displayBounds(24f, 24.5f, 0f, locked = false))

    @Test fun lockedSpanBypassesFloor() = assertEquals(24f to 24.5f, AutoSpan.displayBounds(24f, 24.5f, 5f, locked = true))

    @Test fun defaultsAndPresets() {
        assertEquals(3.0f, AppSettings(MapSettings()).minAutoSpanC)
        assertEquals(listOf(0f, 2f, 3f, 5f, 10f), AutoSpan.PRESETS_C)
    }

    @Test fun persists() {
        val store = MapSettings()
        AppSettings(store).minAutoSpanC = 5f
        assertEquals(5f, AppSettings(store).minAutoSpanC)
    }

    @Test fun presetLabelsFollowUnit() {
        assertEquals("Off", AutoSpan.label(TempUnit.CELSIUS, 0f))
        assertEquals("3°C", AutoSpan.label(TempUnit.CELSIUS, 3f))
        assertEquals("5.4°F", AutoSpan.label(TempUnit.FAHRENHEIT, 3f))
        assertEquals("18°F", AutoSpan.label(TempUnit.FAHRENHEIT, 10f))
        assertEquals("5 K", AutoSpan.label(TempUnit.KELVIN, 5f))
    }
}
