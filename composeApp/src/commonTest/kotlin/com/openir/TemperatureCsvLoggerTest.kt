package com.openir

import com.openir.core.CsvRate
import com.openir.core.CsvSample
import com.openir.core.CsvSink
import com.openir.core.TempUnit
import com.openir.core.TemperatureCsvLogger
import com.openir.platform.FileKind
import com.openir.platform.openIrRelativeDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TemperatureCsvLoggerTest {
    private class Sink : CsvSink {
        val text = StringBuilder(); var writes = 0; var finished = 0
        override fun write(bytes: ByteArray) { text.append(bytes.decodeToString()); writes++ }
        override fun finish() { finished++ }
    }
    private val s = CsvSample(centerC = 25.0, maxC = 30.0, minC = 20.0, emissivity = 0.95)
    private fun lines(sink: Sink) = sink.text.toString().split("\r\n").filter { it.isNotEmpty() }

    @Test fun headerIsWrittenImmediately() {
        val sink = Sink(); TemperatureCsvLogger(sink, TempUnit.CELSIUS, startMs = 0)
        assertEquals("timestamp_iso,elapsed_sec,unit,center_temp,max_temp,min_temp,delta_temp,emissivity", lines(sink).single())
        assertTrue(sink.text.endsWith("\r\n")) // RFC 4180 CRLF
    }

    @Test fun celsiusRow() = assertEquals("2026-01-02T03:04:05Z,1.50,°C,25.00,30.00,20.00,10.00,0.95", TemperatureCsvLogger.row("2026-01-02T03:04:05Z", 1.5, TempUnit.CELSIUS, s))

    @Test fun fahrenheitRowConvertsEveryTemperatureAndDelta() =
        assertEquals("t,0.00,°F,77.00,86.00,68.00,18.00,0.95", TemperatureCsvLogger.row("t", 0.0, TempUnit.FAHRENHEIT, s))

    @Test fun kelvinRow() = assertEquals("t,0.00,K,298.15,303.15,293.15,10.00,0.95", TemperatureCsvLogger.row("t", 0.0, TempUnit.KELVIN, s))

    @Test fun deltaIsMaxMinusMinOfTheWrittenValues() {
        val r = TemperatureCsvLogger.row("t", 0.0, TempUnit.CELSIUS, CsvSample(20.004, 20.126, 20.004, 0.9)).split(",")
        assertEquals("0.13", r[6]); assertEquals("20.13", r[4]); assertEquals("20.00", r[5])
    }

    @Test fun fieldsWithCommasQuotesAndNewlinesAreEscaped() {
        assertEquals("plain", TemperatureCsvLogger.field("plain"))
        assertEquals("\"a,b\"", TemperatureCsvLogger.field("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", TemperatureCsvLogger.field("say \"hi\""))
        assertEquals("\"l1\nl2\"", TemperatureCsvLogger.field("l1\nl2"))
    }

    @Test fun samplesAreThrottledToTheInterval() {
        val sink = Sink(); val log = TemperatureCsvLogger(sink, TempUnit.CELSIUS, CsvRate.ONE.ms, startMs = 1_000)
        var written = 0
        for (i in 0..100) if (log.offer(1_000L + i * 40L, "t", s)) written++   // 25 Hz for 4 s
        assertEquals(5, written) // 0 s, 1 s, 2 s, 3 s, 4 s
        assertEquals(5, log.samples)
        assertEquals(CsvRate.entries.map { it.ms }, listOf(500L, 1000L, 2000L, 5000L))
        val fast = TemperatureCsvLogger(Sink(), TempUnit.CELSIUS, CsvRate.HALF.ms, startMs = 0)
        assertEquals(8, (0..100).count { fast.offer(it * 40L, "t", s) })
    }

    @Test fun elapsedIsRelativeToTheStart() {
        val sink = Sink(); val log = TemperatureCsvLogger(sink, TempUnit.CELSIUS, 1000, startMs = 5_000)
        log.offer(5_000, "t0", s); log.offer(7_500, "t1", s); log.stop()
        assertEquals(listOf("0.00", "2.50"), lines(sink).drop(1).map { it.split(",")[1] })
    }

    @Test fun rowsAreFlushedPeriodicallyAndStopFinalisesCleanly() {
        val sink = Sink(); val log = TemperatureCsvLogger(sink, TempUnit.CELSIUS, 1000, startMs = 0, flushIntervalMs = 2000)
        val afterHeader = sink.writes
        log.offer(0, "a", s); log.offer(1000, "b", s)
        assertEquals(afterHeader, sink.writes)                      // buffered
        log.offer(2000, "c", s)
        assertEquals(afterHeader + 1, sink.writes)                  // periodic flush
        log.offer(3000, "d", s)
        log.stop()                                                  // the unflushed tail is written, then the file is finalised
        assertEquals(1 + 4, lines(sink).size); assertEquals(1, sink.finished)
        log.stop(); assertEquals(1, sink.finished)                  // idempotent (disconnect + manual stop)
        assertFalse(log.offer(9000, "late", s)); assertEquals(5, lines(sink).size)
        assertFalse(log.isOpen)
    }

    @Test fun fileNameAndFolder() {
        assertEquals("openir_temp_20260102_030405.csv", TemperatureCsvLogger.fileName(2026, 1, 2, 3, 4, 5))
        assertEquals("CSV", openIrRelativeDir(FileKind.CSV))
        // Sits beside Photos/ and Videos/ under the same root, on every platform (resolved as <root>/<relative dir>/<file>).
        assertEquals(setOf("Photos", "Videos", "CSV"), setOf(FileKind.PHOTO, FileKind.VIDEO, FileKind.CSV).map { openIrRelativeDir(it) }.toSet())
        assertEquals("CSV/openir_temp_20260102_030405.csv", openIrRelativeDir(FileKind.CSV) + "/" + TemperatureCsvLogger.fileName(2026, 1, 2, 3, 4, 5))
    }

    @Test fun disconnectFinalisesTheFileOnce() {
        // The state stops the log when the camera it started on is gone (same rule as video recording); stop() must then close cleanly.
        assertTrue(com.openir.ui.shouldStopRecording("cam-a", "demo")); assertTrue(com.openir.ui.shouldStopRecording("cam-a", null))
        assertFalse(com.openir.ui.shouldStopRecording("cam-a", "cam-a"))
        val sink = Sink(); val log = TemperatureCsvLogger(sink, TempUnit.FAHRENHEIT, 1000, startMs = 0)
        log.offer(0, "t", s); log.offer(1000, "t", s)
        log.stop(); log.stop()
        assertEquals(3, lines(sink).size); assertEquals(1, sink.finished)
    }
}
