package com.openir

import com.openir.core.PlaybackTransport
import com.openir.core.playbackClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTransportTest {
    private fun t(n: Int = 10, stepMs: Long = 40) = PlaybackTransport(LongArray(n) { it * stepMs })

    @Test fun startsPausedOnFrameZero() { val x = t(); assertEquals(0, x.index); assertFalse(x.playing); assertFalse(x.advance(1000)) }

    @Test fun playsAtRecordedTimeAndSpeed() {
        val x = t(); x.play()
        assertTrue(x.advance(80)); assertEquals(2, x.index) // 1x: 80 ms = two frames of 40 ms
        x.setSpeed(2f); x.advance(40); assertEquals(4, x.index)
        x.setSpeed(0.25f); x.advance(160); assertEquals(5, x.index) // 160 ms * 0.25 = 40 ms
    }

    @Test fun neverSkipsForwardOnAStall() { val x = t(100); x.play(); x.advance(10_000); assertEquals(6, x.index) } // capped at 250 ms

    @Test fun stopsOnTheLastFrameAndPlayRestarts() {
        val x = t(5); x.play(); x.advance(250); x.advance(250)
        assertEquals(4, x.index); assertFalse(x.playing); assertTrue(x.ended)
        x.play(); assertEquals(0, x.index); assertTrue(x.playing); assertFalse(x.ended)
    }

    @Test fun stepPausesAndClamps() {
        val x = t(); x.play(); x.step(1); assertFalse(x.playing); assertEquals(1, x.index)
        x.step(-5); assertEquals(0, x.index); x.step(100); assertEquals(9, x.index)
    }

    @Test fun seekKeepsPlayStateAndContinuesFromThere() {
        val x = t(); x.play(); x.seek(5); assertTrue(x.playing); x.advance(40); assertEquals(6, x.index)
        x.pause(); x.seek(2); assertFalse(x.playing); assertEquals(80L, x.timeMs)
    }

    @Test fun irregularTimelineUsesRecordedTimes() {
        val x = PlaybackTransport(longArrayOf(0, 40, 400, 440)); x.play()
        x.advance(250); assertEquals(1, x.index) // frame 2 is not due until 400 ms
        x.advance(100); assertEquals(1, x.index) // 350 ms
        x.advance(100); assertEquals(3, x.index) // 450 ms: frames 2 (400) and 3 (440) are both due, the newest is shown
    }

    @Test fun speedsAreTheDocumentedSetAndCycle() {
        val x = t(); assertEquals(1f, x.speed)
        x.setSpeed(3f); assertEquals(1f, x.speed) // not a supported speed
        x.cycleSpeed(); assertEquals(2f, x.speed); x.cycleSpeed(); x.cycleSpeed(); assertEquals(0.25f, x.speed)
        assertEquals("0.25x", PlaybackTransport.label(0.25f)); assertEquals("2x", PlaybackTransport.label(2f))
    }

    @Test fun singleFrameHasNothingToPlay() { val x = t(1); x.play(); assertFalse(x.playing) }

    @Test fun clockText() { assertEquals("0:00.0", playbackClock(0)); assertEquals("1:05.3", playbackClock(65_320)) }
}
