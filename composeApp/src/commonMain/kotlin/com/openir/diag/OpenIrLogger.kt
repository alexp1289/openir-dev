package com.openir.diag

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Clock

/** A manual capture that is running. */
data class CaptureState(val active: Boolean = false, val startedAtMs: Long = 0, val eventCount: Int = 0)

/** A manual capture that was ended and is waiting for its required description. */
class FrozenCapture(
    val header: List<String>, val startedAtMs: Long, val endedAtMs: Long, val entries: List<LogEntry>, val droppedEvents: Int,
    /** Hardware-verification lines the active driver contributed when the capture ended (empty for cameras without any). */
    val hardware: List<String> = emptyList(),
)

sealed interface SaveOutcome {
    data class Saved(val fileName: String) : SaveOutcome
    /** The description was blank: nothing was written and the capture is kept. */
    data object DescriptionRequired : SaveOutcome
    data class Failed(val message: String) : SaveOutcome
}

/**
 * Process-wide, thread-safe structured logger shared by every platform and camera driver.
 *
 * - Every event goes to the console / Logcat (via [consoleSink]), a ring buffer of the last [RING_CAPACITY] entries and,
 *   while a manual capture runs, the capture buffer.
 * - WARN / ERROR events and fatal crashes are written immediately to `openir-crash-YYYY-MM-DD_HH-mm-ss.md`.
 * - 25 Hz frame-loop anomalies must use [throttled] so they cannot flood any of the above.
 * - Never log images, thermal pixel data or personal data: only events, ids and error messages.
 *
 * Camera drivers tag events with their `driverId` and pass [LogMeta] fields (`vidPid`, `frameSerial`, `gainMode`, `usbEndpoint`).
 */
object OpenIrLogger {
    const val RING_CAPACITY = 1000
    const val CAPTURE_CAPACITY = 20_000
    const val MAX_CRASH_FILES = 10
    const val MAX_ERROR_FILE_BYTES = 256 * 1024
    const val DEFAULT_THROTTLE_MS = 2000L

    /** Source of "now" (epoch ms); replaced in tests. */
    @Volatile var clock: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    /** Platform console / Logcat output. */
    @Volatile var consoleSink: ((LogEntry) -> Unit)? = null
    /** Environment lines (app version, OS, device) for automatic reports. */
    @Volatile var environment: () -> List<String> = { DiagnosticLogger.headerProvider() }
    /** Optional hardware-verification lines of the active camera driver (empty when it has none); appended to every report. */
    @Volatile var hardwareDiagnostics: () -> List<String> = { emptyList() }
    /** Lowest level recorded outside a manual capture (a capture temporarily records everything). */
    @Volatile var baseLevel: LogLevel = LogLevel.INFO

    private val lock = LogLock()
    private val ring = ArrayDeque<LogEntry>()
    private var store: ReportStore? = null
    private var errorFile: String? = null
    private var errorBytes = 0
    private val lastEmit = HashMap<String, Long>()
    private val suppressed = HashMap<String, Int>()

    @Volatile private var captureActive = false
    private var captureStart = 0L
    private var captureHeader: List<String> = emptyList()
    private val captureEntries = ArrayDeque<LogEntry>()
    private var captureDropped = 0

    private val _captureState = MutableStateFlow(CaptureState())
    /** Live state of the manual capture (drives the Settings indicator). */
    val captureState: StateFlow<CaptureState> = _captureState
    private val _pending = MutableStateFlow<FrozenCapture?>(null)
    /** The ended capture that still needs a description (survives screen changes and Activity pause / resume). */
    val pendingCapture: StateFlow<FrozenCapture?> = _pending

    /** Attaches the report storage. Entries logged earlier stay in the ring buffer and are included in the first report. */
    fun init(store: ReportStore?) = lock.withLock { this.store = store; runCatching { store?.prepareFolders() } }

    fun isLoggable(level: LogLevel) = level >= (if (captureActive) LogLevel.VERBOSE else baseLevel)

    fun v(tag: String, message: String, meta: Map<String, String> = emptyMap()) = log(LogLevel.VERBOSE, tag, message, meta)
    fun d(tag: String, message: String, meta: Map<String, String> = emptyMap()) = log(LogLevel.DEBUG, tag, message, meta)
    fun i(tag: String, message: String, meta: Map<String, String> = emptyMap()) = log(LogLevel.INFO, tag, message, meta)
    fun w(tag: String, message: String, meta: Map<String, String> = emptyMap(), t: Throwable? = null) = log(LogLevel.WARN, tag, message, meta, t)
    fun e(tag: String, message: String, meta: Map<String, String> = emptyMap(), t: Throwable? = null) = log(LogLevel.ERROR, tag, message, meta, t)

    fun log(level: LogLevel, tag: String, message: String, meta: Map<String, String> = emptyMap(), t: Throwable? = null) =
        record(level, tag, message, meta, t)

    /** Hot-path variant: at most one event per [key] every [intervalMs]; the next one reports how many were suppressed. */
    fun throttled(level: LogLevel, tag: String, key: String, message: String, meta: Map<String, String> = emptyMap(), intervalMs: Long = DEFAULT_THROTTLE_MS): Boolean {
        val now = clock()
        val skipped: Int = lock.withLock {
            val last = lastEmit[key]
            if (last != null && now - last < intervalMs) { suppressed[key] = (suppressed[key] ?: 0) + 1; -1 }
            else {
                if (lastEmit.size > 256) { lastEmit.clear(); suppressed.clear() }
                lastEmit[key] = now
                suppressed.remove(key) ?: 0
            }
        }
        if (skipped < 0) return false
        log(level, tag, if (skipped > 0) "$message (+$skipped similar suppressed)" else message, meta)
        return true
    }

    /** Entry point of the [DiagnosticLogger] facade: same pipeline. */
    internal fun fromLegacy(level: LogLevel, tag: String, message: String, t: Throwable?) =
        record(level, tag, message, emptyMap(), t)

    private sealed interface Persist {
        class NewFile(val name: String, val text: String) : Persist
        class Append(val name: String, val text: String) : Persist
    }

    private fun record(level: LogLevel, tag: String, message: String, meta: Map<String, String>, t: Throwable?) {
        val entry = try {
            if (!isLoggable(level)) return
            LogEntry(clock(), level, tag, message, meta, t?.stackTraceToString())
        } catch (_: Throwable) { return }
        var persist: Persist? = null
        runCatching {
            lock.withLock {
                if (ring.size >= RING_CAPACITY) ring.removeFirst()
                ring.addLast(entry)
                if (captureActive) {
                    if (captureEntries.size >= CAPTURE_CAPACITY) { captureEntries.removeFirst(); captureDropped++ }
                    captureEntries.addLast(entry)
                    _captureState.value = CaptureState(true, captureStart, captureEntries.size + captureDropped)
                }
                if (level >= LogLevel.WARN && store != null) persist = planErrorPersist(entry)
            }
        }
        runCatching { consoleSink?.invoke(entry) }
        persist?.let { p -> runCatching { executePersist(p) } }
    }

    /** Called under [lock]. The first WARN/ERROR of a run creates the file with a snapshot; later ones append a single line. */
    private fun planErrorPersist(entry: LogEntry): Persist? {
        val s = store ?: return null
        val name = errorFile
        if (name == null) {
            val unique = DiagnosticReports.uniqueName(runCatching { s.namesIn(ReportCategory.CRASH) }.getOrDefault(emptyList()), entry.epochMs, DiagnosticReports::crashFileName)
            errorFile = unique
            val text = DiagnosticReports.crashReport(
                "Automatically saved because OpenIR logged a ${entry.level.name}: ${entry.tag}: ${entry.message.lineSequence().first()}",
                runCatching { environment() }.getOrDefault(emptyList()), ring.toList(), entry.epochMs, fatal = false, hardware = hardwareLines(),
            ) + "\n"
            errorBytes = text.length
            return Persist.NewFile(unique, text)
        }
        val line = "\n```text\n${entry.format()}\n```\n"
        if (errorBytes + line.length > MAX_ERROR_FILE_BYTES) return null
        errorBytes += line.length
        return Persist.Append(name, line)
    }

    private fun executePersist(p: Persist) {
        val s = store ?: return
        when (p) {
            is Persist.NewFile -> { s.appendReport(ReportCategory.CRASH, p.name, p.text); pruneCrashFiles(s) }
            is Persist.Append -> s.appendReport(ReportCategory.CRASH, p.name, p.text)
        }
    }

    private fun pruneCrashFiles(s: ReportStore) {
        val crash = s.listReports().filter { it.category == ReportCategory.CRASH }.sortedBy { it.fileName }
        if (crash.size > MAX_CRASH_FILES) crash.take(crash.size - MAX_CRASH_FILES).forEach { s.deleteReport(it) }
    }

    /** Writes a fatal crash synchronously (the process is about to die): auto description + the ring buffer leading up to it. */
    fun crash(threadName: String, t: Throwable) {
        val now = clock()
        val entry = LogEntry(now, LogLevel.ERROR, "Crash", "Uncaught exception on thread \"$threadName\"", emptyMap(), t.stackTraceToString())
        val (snapshot, capturing, count) = lock.withLock {
            ring.addLast(entry); if (ring.size > RING_CAPACITY) ring.removeFirst()
            Triple(ring.toList(), captureActive, captureEntries.size)
        }
        runCatching { consoleSink?.invoke(entry) }
        runCatching {
            val s = store ?: return
            val name = DiagnosticReports.uniqueName(s.namesIn(ReportCategory.CRASH), now, DiagnosticReports::crashFileName)
            val description = "OpenIR crashed: ${t::class.simpleName ?: "Throwable"}: ${t.message ?: "(no message)"} on thread \"$threadName\"" +
                if (capturing) ". A manual log capture was running ($count events)." else ""
            s.appendReport(ReportCategory.CRASH, name, DiagnosticReports.crashReport(description, runCatching { environment() }.getOrDefault(emptyList()), snapshot, now, fatal = true, hardware = hardwareLines()) + "\n")
            pruneCrashFiles(s)
        }
    }

    /** Empties the in-memory background buffer; the next WARN/ERROR starts a fresh crash file. */
    fun clearBackground() = lock.withLock { ring.clear(); errorFile = null; errorBytes = 0 }

    /** Copy of the rolling ring buffer, oldest first. */
    fun snapshot(): List<LogEntry> = lock.withLock { ring.toList() }

    // ---- manual capture: Start Log -> End Log -> required description -> Save Log ------------------------------

    /** Starts recording and raises verbosity to VERBOSE. Returns false when a capture is already running. */
    fun startCapture(header: List<String>): Boolean {
        val started = lock.withLock {
            if (captureActive) false
            else {
                captureActive = true; captureStart = clock(); captureHeader = header
                captureEntries.clear(); captureDropped = 0
                _pending.value = null
                _captureState.value = CaptureState(true, captureStart, 0)
                true
            }
        }
        if (started) i("Diag", "Manual log capture started")
        return started
    }

    /** Freezes the capture, restores normal verbosity and parks the result as [pendingCapture]. Null when nothing was running. */
    fun endCapture(): FrozenCapture? {
        i("Diag", "Manual log capture ended")
        return lock.withLock {
            if (!captureActive) null
            else {
                captureActive = false
                val frozen = FrozenCapture(captureHeader, captureStart, clock(), captureEntries.toList(), captureDropped, hardwareLines())
                captureEntries.clear(); captureDropped = 0
                _captureState.value = CaptureState()
                _pending.value = frozen
                frozen
            }
        }
    }

    /** Throws away the pending capture. */
    fun discardPending() { _pending.value = null }

    /** Saves [capture] as `openir-log-YYYY-MM-DD_HH-mm-ss.md`. A blank [description] is rejected and nothing is written. */
    fun saveCapture(capture: FrozenCapture, description: String): SaveOutcome {
        if (description.isBlank()) return SaveOutcome.DescriptionRequired
        val s = store ?: return SaveOutcome.Failed("Log storage is not available on this platform")
        val name = saveReport(s, ReportCategory.MANUAL, DiagnosticReports.manualReport(description, capture), capture.endedAtMs)
            ?: return SaveOutcome.Failed("Could not write the log file to ${s.describeReportLocation()}")
        if (_pending.value === capture) _pending.value = null
        return SaveOutcome.Saved(name)
    }

    /** Builds (and optionally saves) a report of the rolling background buffer. [description] may be blank. */
    fun backgroundReportText(description: String?, header: List<String>): String =
        DiagnosticReports.backgroundReport(description, header, snapshot(), clock(), hardware = hardwareLines())

    fun saveBackground(description: String?, header: List<String>): SaveOutcome {
        val s = store ?: return SaveOutcome.Failed("Log storage is not available on this platform")
        val now = clock()
        val name = saveReport(s, ReportCategory.BACKGROUND, DiagnosticReports.backgroundReport(description, header, snapshot(), now, hardware = hardwareLines()), now)
            ?: return SaveOutcome.Failed("Could not write the log file to ${s.describeReportLocation()}")
        return SaveOutcome.Saved(name)
    }

    /** The active driver's hardware-verification lines; a failing hook must never break a report. */
    private fun hardwareLines(): List<String> = runCatching { hardwareDiagnostics() }.getOrDefault(emptyList())

    private fun saveReport(s: ReportStore, category: ReportCategory, text: String, at: Long): String? {
        val name = DiagnosticReports.uniqueName(runCatching { s.namesIn(category) }.getOrDefault(emptyList()), at, DiagnosticReports::logFileName)
        return if (runCatching { s.appendReport(category, name, text) }.getOrDefault(false)) name else null
    }

    private fun ReportStore.namesIn(category: ReportCategory) = listReports().filter { it.category == category }.map { it.fileName }

    internal fun resetForTest() = lock.withLock {
        ring.clear(); store = null; errorFile = null; errorBytes = 0; lastEmit.clear(); suppressed.clear()
        captureActive = false; captureEntries.clear(); captureDropped = 0; captureHeader = emptyList()
        _captureState.value = CaptureState(); _pending.value = null
        clock = { Clock.System.now().toEpochMilliseconds() }; consoleSink = null; baseLevel = LogLevel.INFO
        environment = { emptyList() }; hardwareDiagnostics = { emptyList() }
    }
}
