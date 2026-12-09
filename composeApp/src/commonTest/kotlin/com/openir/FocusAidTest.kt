package com.openir

import com.openir.core.FocusConfig
import com.openir.core.FocusReading
import com.openir.core.FocusScorer
import com.openir.core.FocusState
import com.openir.core.FocusTracker
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusAidTest {
    // ---- synthetic matrices (all sizes are test parameters: the scorer is sensor-agnostic) ----

    /** Deterministic blocky "board" pattern: 4x4 blocks with pseudo-random levels, many hard edges. */
    private fun blocks(w: Int, h: Int, lo: Int = 20_000, hi: Int = 20_400): IntArray {
        val m = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val bx = x / 4; val by = y / 4
            val v = ((bx * 73856093) xor (by * 19349663)) ushr 3 and 1
            m[y * w + x] = if (v == 1) hi else lo
        }
        return m
    }

    /** Separable box blur with radius [k] (k = 0 returns a copy). Clamp-to-edge. */
    private fun blur(src: IntArray, w: Int, h: Int, k: Int): IntArray {
        if (k == 0) return src.copyOf()
        val tmp = IntArray(w * h); val out = IntArray(w * h)
        val d = 2 * k + 1
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (i in -k..k) s += src[y * w + (x + i).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / d
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (i in -k..k) s += tmp[(y + i).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / d
        }
        return out
    }

    private fun score(m: IntArray, w: Int, h: Int, scorer: FocusScorer = FocusScorer()): FocusReading = scorer.measure(m, w, h)

    // ---- scorer ----

    @Test fun scoreFallsAsTheImageIsBlurred() {
        for ((w, h) in listOf(256 to 192, 160 to 120)) {
            val sharp = blocks(w, h)
            val scores = (0..4).map { k -> score(blur(sharp, w, h, k), w, h) }
            assertTrue(scores.all { it.valid }, "$w x $h all valid")
            for (i in 1 until scores.size) assertTrue(scores[i].score < scores[i - 1].score, "$w x $h blur ${i - 1} -> $i: ${scores.map { it.score }}")
        }
    }

    @Test fun flatSceneIsInvalid() {
        val w = 64; val h = 48
        val r = score(IntArray(w * h) { 20_000 }, w, h)
        assertFalse(r.valid)
        assertEquals(0, r.contrast)
    }

    @Test fun lowContrastNoiseIsInvalid() {
        val w = 64; val h = 48
        // +-5 count noise: contrast ~10 < default minContrast 40, so there is nothing to focus on.
        val m = IntArray(w * h) { 20_000 + ((it * 2654435761L).toInt() ushr 28) % 10 - 5 }
        assertFalse(score(m, w, h).valid)
    }

    @Test fun scoreIsInvariantToOffsetAndRoughlyToGain() {
        val w = 128; val h = 96
        val base = blocks(w, h, 20_000, 20_400)
        val r0 = score(base, w, h)
        val shifted = score(IntArray(base.size) { base[it] + 3_000 }, w, h)
        assertEquals(r0.score, shifted.score, 1e-9, "offset must not change the score")
        // Doubling the spread about the same minimum doubles gradient and contrast alike.
        val gained = score(IntArray(base.size) { 20_000 + (base[it] - 20_000) * 2 }, w, h)
        assertEquals(r0.score, gained.score, 1e-9, "gain must not change the score")
        assertEquals(r0.contrast * 2, gained.contrast)
    }

    @Test fun oneHotPixelDoesNotMakeABlurredImageOutscoreASharpOne() {
        val w = 128; val h = 96
        val sharp = blocks(w, h)
        val soft = blur(sharp, w, h, 3)
        soft[(h / 2) * w + w / 2] = 60_000 // hotspot / reflection in the middle of the ROI
        assertTrue(score(sharp, w, h).score > score(soft, w, h).score)
    }

    @Test fun measureReadsOnlyAndIsRepeatable() {
        val w = 64; val h = 48
        val m = blocks(w, h)
        val copy = m.copyOf()
        val scorer = FocusScorer()
        val a = scorer.measure(m, w, h); val b = scorer.measure(m, w, h)
        assertContentEquals(copy, m)
        assertEquals(a.score, b.score)
        assertEquals(a.contrast, b.contrast)
    }

    @Test fun scorerFollowsTheMatrixSizeItIsGiven() {
        val scorer = FocusScorer() // one instance across a "camera swap"
        assertTrue(scorer.measure(blocks(160, 120), 160, 120).valid)
        assertTrue(scorer.measure(blocks(256, 192), 256, 192).valid)
        assertTrue(scorer.measure(blocks(160, 120), 160, 120).valid)
    }

    @Test fun degenerateInputsAreInvalidNotCrashes() {
        val s = FocusScorer()
        assertFalse(s.measure(IntArray(9), 3, 3).valid)
        assertFalse(s.measure(IntArray(10), 64, 48).valid) // array smaller than width * height
        assertFalse(s.measure(IntArray(0), 0, 0).valid)
        assertTrue(s.measure(blocks(8, 8), 8, 8).let { true }) // tiny but legal: must simply not throw
    }

    @Test fun noiseFloorIsSubtractedAndClamped() {
        val w = 128; val h = 96
        val m = blocks(w, h)
        val plain = score(m, w, h).score
        assertTrue(score(m, w, h, FocusScorer(noiseFloor = 10.0)).score < plain)
        assertEquals(0.0, score(m, w, h, FocusScorer(noiseFloor = 1e9)).score)
    }

    // ---- tracker ----

    private val dt = 40L // 25 Hz

    /** Feeds [scores] at 25 Hz with constant contrast; returns the state after each frame. */
    private fun run(t: FocusTracker, scores: List<Double>, startMs: Long = 0L, contrast: Int = 100): List<FocusState> =
        scores.mapIndexed { i, s -> t.update(FocusReading(s, contrast, true), startMs + i * dt) }

    private fun ramp(from: Double, to: Double, n: Int) = List(n) { from + (to - from) * (it + 1) / n }

    @Test fun startsInactiveAndFlatSceneStaysInactive() {
        val t = FocusTracker()
        assertEquals(FocusState.INACTIVE, t.state)
        assertEquals(FocusState.INACTIVE, t.update(FocusReading.INVALID, 0))
    }

    @Test fun sweepThroughFocusGoesRedGreenRedGreen() {
        val t = FocusTracker()
        val settle = List(8) { 0.20 }
        val up = ramp(0.20, 1.00, 25)
        val atPeak = List(10) { 1.00 }
        val down = ramp(1.00, 0.40, 20)
        val soft = List(10) { 0.40 }
        val back = ramp(0.40, 1.00, 20)
        val again = List(10) { 1.00 }
        var now = 0L
        fun phase(s: List<Double>): FocusState { val r = run(t, s, now); now += s.size * dt; return r.last() }

        phase(settle)
        assertEquals(FocusState.RED, t.state, "still in warmup")
        phase(up)
        assertEquals(FocusState.GREEN, phase(atPeak), "at the peak")
        assertEquals(FocusState.RED, phase(down), "overshot")
        assertEquals(FocusState.RED, phase(soft), "still soft")
        phase(back)
        assertEquals(FocusState.GREEN, phase(again), "back at the peak")
    }

    @Test fun firstFramesAreRedEvenThoughTheyAreTheTrivialPeak() {
        val t = FocusTracker(FocusConfig(warmupFrames = 8))
        val states = run(t, List(8) { 0.9 })
        assertTrue(states.all { it == FocusState.RED }, "$states")
        assertEquals(FocusState.GREEN, run(t, List(6) { 0.9 }, startMs = 8 * dt).last())
    }

    @Test fun hysteresisPreventsFlickerInTheBand() {
        val t = FocusTracker()
        run(t, List(30) { 1.0 })
        assertEquals(FocusState.GREEN, t.state)
        // Ratio wanders between exit (0.85) and enter (0.92): GREEN must hold.
        val wander = List(60) { if (it % 2 == 0) 0.89 else 0.91 }
        val states = run(t, wander, startMs = 30 * dt)
        assertTrue(states.all { it == FocusState.GREEN }, "left green inside the hysteresis band")
    }

    @Test fun redDoesNotTurnGreenInsideTheBand() {
        val t = FocusTracker(FocusConfig(smoothing = 1.0, peakHalfLifeMs = 1_000_000))
        run(t, List(20) { 1.0 })
        run(t, List(10) { 0.5 }, startMs = 20 * dt)
        assertEquals(FocusState.RED, t.state)
        val states = run(t, List(30) { 0.90 }, startMs = 30 * dt) // 0.90 < enter 0.92
        assertTrue(states.all { it == FocusState.RED })
    }

    @Test fun aSingleGlitchFrameDoesNotFlipTheState() {
        val t = FocusTracker(FocusConfig(smoothing = 1.0, peakHalfLifeMs = 1_000_000))
        run(t, List(30) { 1.0 })
        assertEquals(FocusState.GREEN, t.update(FocusReading(0.1, 100, true), 30 * dt))
        assertEquals(FocusState.GREEN, t.update(FocusReading(0.1, 100, true), 31 * dt)) // 2 of 3: still green
        assertEquals(FocusState.GREEN, t.update(FocusReading(1.0, 100, true), 32 * dt)) // recovered: pending cleared
        assertEquals(FocusState.GREEN, t.update(FocusReading(0.1, 100, true), 33 * dt))
        assertEquals(FocusState.GREEN, t.update(FocusReading(0.1, 100, true), 34 * dt))
    }

    @Test fun staleHighPeakDecaysSoAnAcceptableImageTurnsGreenAgain() {
        val t = FocusTracker(FocusConfig(peakHalfLifeMs = 1_000))
        run(t, List(30) { 1.0 })
        run(t, List(10) { 0.5 }, startMs = 30 * dt) // 0.4 s: peak has only decayed to ~0.76, so 0.5 is still soft
        assertEquals(FocusState.RED, t.state)
        // 10 s later the old peak has decayed to ~0.1% of itself, so a steady 0.5 is now the reference.
        val later = 40 * dt
        val states = run(t, List(400) { 0.5 }, startMs = later)
        assertEquals(FocusState.GREEN, states.last())
    }

    @Test fun sceneChangeRestartsThePeakInsteadOfStickingRed() {
        val t = FocusTracker(FocusConfig(peakHalfLifeMs = 1_000_000))
        run(t, List(30) { 1.0 }, contrast = 400) // rich board area
        assertEquals(FocusState.GREEN, t.state)
        // Camera moves onto a bare area: contrast drops 4x and so does the score; this must not read as "defocused" forever.
        val states = run(t, List(30) { 0.2 }, startMs = 30 * dt, contrast = 100)
        assertEquals(FocusState.RED, states.first(), "restart goes through warmup, not an instant green")
        assertEquals(FocusState.GREEN, states.last())
    }

    @Test fun shortInvalidGapHoldsThePeakButTurnsTheDotInactive() {
        val t = FocusTracker(FocusConfig(smoothing = 1.0, peakHalfLifeMs = 1_000_000, invalidResetMs = 2_000))
        run(t, List(30) { 1.0 })
        assertEquals(FocusState.INACTIVE, t.update(FocusReading.INVALID, 30 * dt))
        assertEquals(FocusState.INACTIVE, t.update(FocusReading.INVALID, 31 * dt))
        // Back with a clearly worse score: the held peak (1.0) is still the reference, so red, not a fresh green.
        val states = run(t, List(10) { 0.4 }, startMs = 32 * dt)
        assertEquals(FocusState.RED, states.last())
    }

    @Test fun longInvalidGapForgetsThePeak() {
        val t = FocusTracker(FocusConfig(smoothing = 1.0, peakHalfLifeMs = 1_000_000, invalidResetMs = 2_000))
        run(t, List(30) { 1.0 })
        t.update(FocusReading.INVALID, 1_000)
        t.update(FocusReading.INVALID, 3_500) // > 2 s continuously invalid
        assertEquals(FocusState.INACTIVE, t.state)
        val states = run(t, List(20) { 0.4 }, startMs = 3_600)
        assertEquals(FocusState.GREEN, states.last(), "0.4 is the new reference after the reset")
    }

    @Test fun resetClearsEverything() {
        val t = FocusTracker()
        run(t, List(30) { 1.0 })
        assertEquals(FocusState.GREEN, t.state)
        t.reset()
        assertEquals(FocusState.INACTIVE, t.state)
        assertEquals(0.0, t.ratio)
        assertEquals(FocusState.RED, run(t, listOf(0.3)).single(), "first frame after reset is warmup red")
    }

    @Test fun decayIsFrameRateIndependent() {
        fun finalRatio(stepMs: Long): Double {
            val t = FocusTracker(FocusConfig(smoothing = 1.0, peakHalfLifeMs = 1_000))
            t.update(FocusReading(1.0, 100, true), 0)
            var now = 0L
            while (now < 2_000) { now += stepMs; t.update(FocusReading(0.1, 100, true), now) }
            return t.ratio
        }
        assertEquals(finalRatio(40), finalRatio(100), 1e-3)
    }

    @Test fun configRejectsNonsense() {
        for (bad in listOf<() -> Any>(
            { FocusConfig(greenExit = 0.95, greenEnter = 0.9) },
            { FocusConfig(confirmFrames = 0) },
            { FocusConfig(smoothing = 0.0) },
            { FocusConfig(sceneChangeRatio = 1.0) },
            { FocusScorer(roiFraction = 0.0) },
        )) {
            var threw = false
            try { bad() } catch (_: IllegalArgumentException) { threw = true }
            assertTrue(threw)
        }
    }

    // ---- end to end: scorer -> tracker on a blur sweep (sharp -> soft -> sharp), no hardware needed ----

    @Test fun blurSweepDrivesTheDotRedThenGreen() {
        val w = 256; val h = 192
        val sharp = blocks(w, h)
        val scorer = FocusScorer(); val t = FocusTracker()
        var now = 0L
        fun feed(k: Int, frames: Int) { repeat(frames) { t.update(scorer.measure(blur(sharp, w, h, k), w, h), now); now += dt } }
        // Turning the ring changes blur a little per frame (a >2x contrast jump in one frame would read as a scene change).
        feed(0, 15); assertEquals(FocusState.GREEN, t.state)          // in focus
        for (k in 1..4) feed(k, 4)
        feed(4, 8); assertEquals(FocusState.RED, t.state)             // turned out of focus
        for (k in 3 downTo 0) feed(k, 4)
        feed(0, 10); assertEquals(FocusState.GREEN, t.state)          // and back
    }
}
