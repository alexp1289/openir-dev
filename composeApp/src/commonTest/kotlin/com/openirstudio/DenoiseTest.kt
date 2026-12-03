package com.openirstudio

import com.openirstudio.core.TemporalDenoiser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DenoiseTest {
    @Test fun depthOneIsPassThrough() {
        val d = TemporalDenoiser(); val a = intArrayOf(1, 2, 3)
        assertTrue(d.filter(a, 1) === a)
    }

    @Test fun averagesSmallNoise() {
        val d = TemporalDenoiser()
        d.filter(IntArray(4) { 20000 }, 2)
        val out = d.filter(IntArray(4) { 20010 }, 2)
        assertEquals(20005, out[0])
    }

    @Test fun largeStepIsNotGhosted() {
        val d = TemporalDenoiser()
        d.filter(IntArray(8) { 20000 }, 4)
        val out = d.filter(IntArray(8) { 26000 }, 4)
        assertEquals(26000, out[0]) // whole-frame change resets and passes the genuine frame through
        assertEquals(26000, d.filter(IntArray(8) { 26000 }, 4)[0])
    }
}
