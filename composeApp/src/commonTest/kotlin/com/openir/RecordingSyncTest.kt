package com.openir

import com.openir.core.AudioTimeline
import com.openir.core.SampleInterleaver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecordingSyncTest {
    private val rate = 44_100
    private fun us(samples: Int) = samples * 1_000_000L / rate

    /** Feeds [chunks] of 2048 samples whose real arrival times are given by [endUs]; returns the total samples emitted. */
    private fun run(t: AudioTimeline, chunks: Int, endUs: (Int) -> Long): Int {
        var total = 0
        repeat(chunks) { i ->
            val s = t.plan(2048, endUs(i))
            total += s.silence
            t.advance(s.silence)
            val n = 2048 - s.drop
            total += n; t.advance(n)
        }
        return total
    }

    @Test fun startupLatencyBecomesLeadingSilence() {
        val t = AudioTimeline(rate)
        val s = t.plan(2048, 100_000 + us(2048)) // mic delivered its first data 100 ms after the reference
        assertEquals(100_000L * rate / 1_000_000L, s.silence.toLong())
    }

    @Test fun steadyStreamNeedsNoCorrection() {
        val t = AudioTimeline(rate)
        val total = run(t, 600) { i -> us(2048) * (i + 1) }
        assertEquals(600 * 2048, total)
    }

    @Test fun jitterIsNotMistakenForAGap() {
        val t = AudioTimeline(rate)
        // every 7th read is 60 ms late (but the next one is on time again): nothing sustained, so no silence is inserted
        val total = run(t, 600) { i -> us(2048) * (i + 1) + if (i % 7 == 3) 60_000 else 0 }
        assertEquals(600 * 2048, total)
    }

    @Test fun lostDataKeepsTimelineOnWallClock() {
        val t = AudioTimeline(rate)
        // 1 s of data lost after chunk 100: later chunks arrive 1 s "late"
        val total = run(t, 300) { i -> us(2048) * (i + 1) + if (i >= 100) 1_000_000 else 0 }
        val expectedUs = us(2048) * 300 + 1_000_000
        assertTrue(kotlin.math.abs(us(total) - expectedUs) < 30_000, "drift ${us(total) - expectedUs}")
    }

    @Test fun slowDriftIsCorrectedWithoutLargeError() {
        val t = AudioTimeline(rate)
        // audio clock runs 0.1 % slow: after ~5 min the raw sample count would be ~300 ms behind the video clock
        val total = run(t, 3200) { i -> (us(2048) * (i + 1) * 1001L / 1000L) }
        val expectedUs = us(2048) * 3200L * 1001L / 1000L
        assertTrue(kotlin.math.abs(us(total) - expectedUs) < 60_000, "drift ${us(total) - expectedUs}")
    }

    @Test fun interleaverWritesInGlobalOrderAndWaitsForSlowTrack() {
        val out = ArrayList<Pair<Int, Long>>()
        val q = SampleInterleaver<Unit>(2, setOf(0, 1)) { tr, pts, _ -> out += tr to pts }
        q.offer(0, 0, Unit); q.offer(0, 40_000, Unit); q.offer(0, 80_000, Unit)
        q.pump()
        assertTrue(out.isEmpty(), "must wait for the audio track")
        q.offer(1, 20_000, Unit); q.offer(1, 60_000, Unit)
        q.pump()
        assertEquals(listOf(0 to 0L, 1 to 20_000L, 0 to 40_000L, 1 to 60_000L), out)
        q.end(1); q.end(0); q.pump()
        assertEquals(0 to 80_000L, out.last())
        assertEquals(listOf(0L, 20_000L, 40_000L, 60_000L, 80_000L), out.map { it.second })
    }

    @Test fun interleaverClampsBackwardTimestampsAndIgnoresInactiveTrack() {
        val out = ArrayList<Long>()
        val q = SampleInterleaver<Unit>(2, setOf(0)) { _, pts, _ -> out += pts }
        q.offer(0, 100, Unit); q.offer(0, 90, Unit); q.offer(0, 120, Unit)
        q.pump()
        assertEquals(listOf(100L, 100L, 120L), out)
    }
}
