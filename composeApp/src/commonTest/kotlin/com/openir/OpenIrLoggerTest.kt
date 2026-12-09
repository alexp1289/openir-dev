package com.openir

import com.openir.diag.DiagnosticReports
import com.openir.diag.LogEntry
import com.openir.diag.LogLevel
import com.openir.diag.LogMeta
import com.openir.diag.OpenIrLogger
import com.openir.diag.ReportCategory
import com.openir.diag.ReportStore
import com.openir.diag.SavedReport
import com.openir.diag.SaveOutcome
import com.openir.diag.buildSessionHeader
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MemStore : ReportStore {
    /** Keyed by `<subfolder>/<file name>`, like the real folder layout. */
    val paths = LinkedHashMap<String, String>()
    val files: Map<String, String> get() = paths.mapKeys { it.key.substringAfterLast('/') }
    var prepared = 0
    override fun prepareFolders() { prepared++ }
    override fun clearReports(): Int { val n = paths.size; paths.clear(); prepareFolders(); return n }
    private fun key(r: SavedReport) = (if (r.subDir.isEmpty()) "" else r.subDir + "/") + r.fileName
    override fun describeReportLocation() = "mem"
    override fun appendReport(category: ReportCategory, fileName: String, text: String): Boolean { val k = category.dir + "/" + fileName; paths[k] = (paths[k] ?: "") + text; return true }
    override fun listReports() = paths.keys.map { k ->
        val dir = k.substringBeforeLast('/', "")
        val name = k.substringAfterLast('/')
        if (dir.isEmpty()) SavedReport(DiagnosticReports.legacyCategory(name), name, legacy = true) else SavedReport(ReportCategory.entries.first { it.dir == dir }, name)
    }
    override fun readReport(report: SavedReport) = paths[key(report)]
    override fun deleteReport(report: SavedReport) = paths.remove(key(report)) != null
    override fun shareReport(report: SavedReport, subject: String): String? = null
}

class OpenIrLoggerTest {
    private val utc = TimeZone.UTC
    private val t0 = Instant.parse("2026-12-04T15:30:18Z").toEpochMilliseconds()
    private var now = t0

    @BeforeTest fun reset() { OpenIrLogger.resetForTest(); now = t0; OpenIrLogger.clock = { now } }

    @Test fun ringBufferKeepsOnlyTheLast1000() {
        repeat(1100) { OpenIrLogger.i("T", "event $it") }
        val snap = OpenIrLogger.snapshot()
        assertEquals(OpenIrLogger.RING_CAPACITY, snap.size)
        assertEquals("event 100", snap.first().message)
        assertEquals("event 1099", snap.last().message)
    }

    @Test fun driverTagAndStructuredMetadataAreFormatted() {
        val e = LogEntry(t0, LogLevel.WARN, "thermalmaster", "CRC mismatch", LogMeta.of(vidPid = LogMeta.vidPid(0x3474, 0x45A2), frameSerial = 42, gainMode = "HIGH", usbEndpoint = "0x81"))
        assertEquals("2026-12-04 15:30:18.000 W/thermalmaster [vidPid=3474:45A2 frameSerial=42 gainMode=HIGH usbEndpoint=0x81]: CRC mismatch", e.format(utc))
        assertEquals("3474:45A2", LogMeta.vidPid(0x3474, 0x45A2))
        assertTrue(LogMeta.of().isEmpty())
    }

    @Test fun hotPathLoggingIsThrottled() {
        repeat(100) { OpenIrLogger.throttled(LogLevel.WARN, "thermalmaster", "k", "bad packet") }
        assertEquals(1, OpenIrLogger.snapshot().size)
        now += OpenIrLogger.DEFAULT_THROTTLE_MS
        assertTrue(OpenIrLogger.throttled(LogLevel.WARN, "thermalmaster", "k", "bad packet"))
        val snap = OpenIrLogger.snapshot()
        assertEquals(2, snap.size)
        assertTrue(snap.last().message.endsWith("(+99 similar suppressed)"), snap.last().message)
        // other keys are independent
        assertTrue(OpenIrLogger.throttled(LogLevel.WARN, "thermalmaster", "other", "x"))
    }

    @Test fun reportFileNamesUseLocalDateAndTimeToTheSecond() {
        assertEquals("openir-log-2026-12-04_15-30-18.md", DiagnosticReports.logFileName(t0, utc))
        assertEquals("openir-crash-2026-12-04_15-30-18.md", DiagnosticReports.crashFileName(t0, utc))
        assertEquals("openir-log-2026-12-04_20-30-18.md", DiagnosticReports.logFileName(t0, TimeZone.of("Asia/Karachi")))
        assertEquals("2026-12-04 15:30:18", DiagnosticReports.stampOfFileName("openir-log-2026-12-04_15-30-18.md"))
        assertNull(DiagnosticReports.stampOfFileName("notes.md"))
        assertEquals("openir-log-2026-12-04_15-30-19.md", DiagnosticReports.uniqueName(listOf("openir-log-2026-12-04_15-30-18.md"), t0) { DiagnosticReports.logFileName(it, utc) })
    }

    @Test fun manualSaveRequiresADescription() {
        val store = MemStore(); OpenIrLogger.init(store)
        assertTrue(OpenIrLogger.startCapture(listOf("OpenIR test")))
        assertFalse(OpenIrLogger.startCapture(emptyList()), "second start is ignored")
        OpenIrLogger.i("USB", "attach")
        val frozen = assertNotNull(OpenIrLogger.endCapture())
        assertEquals(frozen, OpenIrLogger.pendingCapture.value)
        assertEquals(SaveOutcome.DescriptionRequired, OpenIrLogger.saveCapture(frozen, ""))
        assertEquals(SaveOutcome.DescriptionRequired, OpenIrLogger.saveCapture(frozen, "   \n "))
        assertTrue(store.files.isEmpty(), "nothing written without a description")
        assertNotNull(OpenIrLogger.pendingCapture.value, "capture is kept")
        val saved = OpenIrLogger.saveCapture(frozen, "Camera not detected after plugging in")
        assertEquals(SaveOutcome.Saved("openir-log-" + DiagnosticReports.fileStamp(now) + ".md"), saved)
        assertNull(OpenIrLogger.pendingCapture.value)
        val text = store.files.values.single()
        assertTrue(text.indexOf("Camera not detected after plugging in") < text.indexOf("## Session header"), "description comes first")
        assertEquals("Camera not detected after plugging in", DiagnosticReports.extractDescription(text))
    }

    @Test fun initAndClearPrepareAllSubfolders() {
        val store = MemStore(); OpenIrLogger.init(store)
        assertEquals(1, store.prepared, "folders are created when the store is attached")
        store.clearReports()
        assertEquals(2, store.prepared, "and again after clearing")
    }

    @Test fun reportsAreRoutedToCategorySubfolders() {
        val store = MemStore(); OpenIrLogger.init(store)
        OpenIrLogger.startCapture(emptyList())
        OpenIrLogger.saveCapture(assertNotNull(OpenIrLogger.endCapture()), "manual one")
        now += 1000
        OpenIrLogger.saveBackground("background one", emptyList())
        now += 1000
        OpenIrLogger.w("T", "something failed")
        val stamp = { t: Long -> DiagnosticReports.fileStamp(t) }
        assertEquals(
            setOf("manual/openir-log-${stamp(t0)}.md", "background/openir-log-${stamp(t0 + 1000)}.md", "crashes/openir-crash-${stamp(t0 + 2000)}.md"),
            store.paths.keys,
        )
        assertEquals(3, store.clearReports())
        assertTrue(store.paths.isEmpty())
    }

    @Test fun discardDropsThePendingCapture() {
        OpenIrLogger.startCapture(emptyList()); OpenIrLogger.endCapture()
        OpenIrLogger.discardPending()
        assertNull(OpenIrLogger.pendingCapture.value)
    }

    @Test fun captureRaisesVerbosityAndRestoresIt() {
        OpenIrLogger.v("T", "before")
        assertTrue(OpenIrLogger.snapshot().isEmpty(), "VERBOSE is dropped normally")
        OpenIrLogger.startCapture(emptyList())
        assertEquals(true, OpenIrLogger.captureState.value.active)
        OpenIrLogger.v("T", "during")
        assertTrue(OpenIrLogger.captureState.value.eventCount >= 2)
        val frozen = assertNotNull(OpenIrLogger.endCapture())
        assertTrue(frozen.entries.any { it.message == "during" && it.level == LogLevel.VERBOSE })
        assertFalse(OpenIrLogger.captureState.value.active)
        OpenIrLogger.v("T", "after")
        assertTrue(OpenIrLogger.snapshot().none { it.message == "after" })
    }

    @Test fun warningsAndCrashesAreSavedAutomatically() {
        val store = MemStore(); OpenIrLogger.init(store)
        OpenIrLogger.i("USB", "attach", LogMeta.of(vidPid = "3474:45A2"))
        OpenIrLogger.w("thermalmaster", "handshake slow")
        val crashFile = store.files.keys.single()
        assertEquals("openir-crash-" + DiagnosticReports.fileStamp(now) + ".md", crashFile)
        assertTrue(store.files.getValue(crashFile).contains("USB: attach") || store.files.getValue(crashFile).contains("attach"), "snapshot leads up to the failure")
        assertTrue(DiagnosticReports.extractDescription(store.files.getValue(crashFile)).contains("handshake slow"))
        OpenIrLogger.e("thermalmaster", "read failed")           // same run: appended, not a new file
        assertEquals(1, store.files.size)
        assertTrue(store.files.getValue(crashFile).contains("read failed"))

        now += 5000
        OpenIrLogger.crash("main", IllegalStateException("boom"))
        assertEquals(2, store.files.size)
        val fatal = store.files.getValue("openir-crash-" + DiagnosticReports.fileStamp(now) + ".md")
        assertTrue(DiagnosticReports.extractDescription(fatal).startsWith("OpenIR crashed: IllegalStateException: boom on thread \"main\""))
        assertTrue(fatal.contains("handshake slow"), "ring buffer snapshot is included")
        assertTrue(fatal.contains("IllegalStateException"))
    }

    @Test fun backgroundReportWorksWithoutDescription() {
        OpenIrLogger.i("T", "hello")
        val text = OpenIrLogger.backgroundReportText(null, listOf("OpenIR 1.0"))
        assertTrue(text.contains("no description given"))
        assertTrue(text.contains("hello") && text.contains("- OpenIR 1.0"))
        val withDesc = OpenIrLogger.backgroundReportText("USB flaky", emptyList())
        assertEquals("USB flaky", DiagnosticReports.extractDescription(withDesc))
    }

    @Test fun sessionHeaderListsCameraDriverCapabilitiesUsbAndSettings() {
        val h = buildSessionHeader(listOf("OpenIR 1.0"), "Live", "thermalmaster", "Thermal Master P3", listOf("manualShutter" to true, "gainSwitching" to false), listOf("3474:45A2 Thermal Master P3"), listOf("rotation=90"))
        val text = h.joinToString("\n")
        listOf("OpenIR 1.0", "Driver id: thermalmaster", "Camera model: Thermal Master P3", "manualShutter=yes", "gainSwitching=no", "3474:45A2", "rotation=90").forEach { assertTrue(text.contains(it), it) }
    }

    @Test fun sessionHeaderStatesTheDataSourceSoDemoLogsAreNeverReadAsHardware() {
        val demo = buildSessionHeader(listOf("OpenIR 1.0"), "Demo", null, "Demo Mode (simulated)", emptyList(), emptyList(), emptyList(), simulated = true).joinToString("\n")
        assertTrue(demo.contains("Data source: SIMULATED (Demo Mode)") && demo.contains("NOT hardware telemetry"), demo)
        val real = buildSessionHeader(listOf("OpenIR 1.0"), "Live", "thermalmaster", "Thermal Master P3", emptyList(), emptyList(), emptyList()).joinToString("\n")
        assertTrue(real.contains("Data source: hardware camera") && !real.contains("SIMULATED"), real)
    }

    @Test fun noHardwareSectionWhenTheActiveDriverContributesNothing() {
        val store = MemStore(); OpenIrLogger.init(store)
        OpenIrLogger.i("USB", "attach")
        assertFalse(OpenIrLogger.backgroundReportText(null, emptyList()).contains("Hardware verification"))
        OpenIrLogger.startCapture(emptyList())
        OpenIrLogger.saveCapture(assertNotNull(OpenIrLogger.endCapture()), "no extras")
        assertFalse(store.files.values.single().contains("Hardware verification"))
    }

    @Test fun hardwareLinesAreAppendedToBackgroundManualAndErrorReports() {
        val store = MemStore(); OpenIrLogger.init(store)
        OpenIrLogger.hardwareDiagnostics = { listOf("[P3-HARDWARE-VERIFY]", "reg 1 (Chip ID): 41 43") }
        val bg = OpenIrLogger.backgroundReportText(null, emptyList())
        assertTrue(bg.contains("## Hardware verification\n```text\n[P3-HARDWARE-VERIFY]\nreg 1 (Chip ID): 41 43\n```"), bg)
        assertTrue(bg.indexOf("## Hardware verification") < bg.indexOf("## Log"), "block sits between the header and the log")
        OpenIrLogger.startCapture(emptyList())
        OpenIrLogger.hardwareDiagnostics = { listOf("[P3-HARDWARE-VERIFY]", "frozen at End Log") }
        val frozen = assertNotNull(OpenIrLogger.endCapture())
        OpenIrLogger.hardwareDiagnostics = { emptyList() } // camera unplugged before Save: the frozen copy is still used
        OpenIrLogger.saveCapture(frozen, "p3 check")
        assertTrue(store.files.values.any { it.contains("frozen at End Log") })
        OpenIrLogger.hardwareDiagnostics = { listOf("[P3-HARDWARE-VERIFY]", "at the error") }
        OpenIrLogger.w("thermalmaster", "status error")
        assertTrue(store.files.values.any { it.contains("# OpenIR Error Report") && it.contains("at the error") })
    }

    @Test fun aFailingHardwareHookNeverBreaksAReport() {
        OpenIrLogger.init(MemStore())
        OpenIrLogger.hardwareDiagnostics = { error("driver gone") }
        assertTrue(OpenIrLogger.backgroundReportText(null, emptyList()).startsWith("# OpenIR Diagnostic Log"))
    }
}
